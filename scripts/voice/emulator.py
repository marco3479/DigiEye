"""Audio and UI controls for a read-only DigiEye AVD on macOS."""
import array
import math
import os
import random
import re
import signal
import subprocess
import sys
import tempfile
import time
import wave
import xml.etree.ElementTree as ET
from pathlib import Path

import grpc
from google.protobuf.empty_pb2 import Empty

SAMPLE_RATE = 48000
SDK = Path(os.environ.get("ANDROID_HOME", "/opt/homebrew/share/android-commandlinetools"))
sys.path.insert(0, str(SDK / "emulator/lib"))
proto, service = grpc.protos_and_services("emulator_controller.proto")


def keep_audio(kind, pcm, rate):
    destination = os.environ.get("DIGIEYE_TEST_AUDIO_DIR")
    if not destination:
        return
    folder = Path(destination) / os.environ.get("DIGIEYE_TEST_CASE", "fixture")
    folder.mkdir(parents=True, exist_ok=True)
    with wave.open(str(folder / f"{time.time_ns()}-{kind}.wav"), "wb") as output:
        output.setparams((1, 2, rate, 0, "NONE", ""))
        output.writeframes(pcm)


class Emulator:
    def __init__(self, serial):
        if not re.fullmatch(r"emulator-\d+", serial):
            raise ValueError("Use a disposable DigiEye emulator.")
        self.serial = serial
        registry = Path.home() / "Library/Caches/TemporaryItems/avd/running"
        for path in registry.glob("pid_*.ini"):
            info = dict(line.split("=", 1) for line in path.read_text().splitlines() if "=" in line)
            if info.get("port.serial") == serial.split("-")[1] and info.get("avd.name") == "DigiEye_Voice_QA":
                if "-read-only" not in info["cmdline"] or not info.get("grpc.token"):
                    raise ValueError("Start the fixture AVD with -read-only and -grpc-use-token.")
                self.channel = grpc.insecure_channel("127.0.0.1:" + info["grpc.port"])
                self.stub = service.EmulatorControllerStub(self.channel)
                self.auth = (("authorization", "Bearer " + info["grpc.token"]),)
                break
        else:
            raise RuntimeError("No matching DigiEye emulator discovery file.")

    def disable_host_mic(self):
        self.stub.setMicrophoneState(proto.MicrophoneState(realAudioEnabled=False), metadata=self.auth, timeout=5)
        if self.stub.getMicrophoneState(Empty(), metadata=self.auth, timeout=5).realAudioEnabled:
            raise RuntimeError("The synthetic caller requires the physical host microphone to be off.")

    def adb(self, *args):
        return self.adb_bytes(*args).decode()

    def adb_bytes(self, *args):
        command = [str(SDK / "platform-tools/adb"), "-s", self.serial, *args]
        try:
            return subprocess.check_output(command, timeout=20)
        except subprocess.CalledProcessError as error:
            # The host adb sometimes loses the pipe during a read-only state dump.
            # Never repeat phone inputs or other commands that change state.
            if args[:2] != ("shell", "dumpsys") or error.returncode != -signal.SIGPIPE:
                raise
            return subprocess.check_output(command, timeout=20)

    def ui(self):
        self.adb("shell", "uiautomator", "dump", "/data/local/tmp/digieye-voice.xml")
        root = ET.fromstring(self.adb("exec-out", "cat", "/data/local/tmp/digieye-voice.xml"))
        return {label: node for node in root.iter("node")
                for label in [node.get("text"), node.get("content-desc"), node.get("resource-id")] if label}

    def control(self, title, tap=False, timeout=25):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            nodes = self.ui()
            if title in nodes:
                if tap:
                    left, top, right, bottom = map(int, re.findall(r"\d+", nodes[title].get("bounds")))
                    self.adb("shell", "input", "tap", str((left + right) // 2), str((top + bottom) // 2))
                return
            time.sleep(.25)
        visible = [key for key in nodes if ":id/" not in key]
        raise AssertionError("Expected Android control: " + title + ". Visible: " + repr(visible)[:600])

    def say(self, phrase, voice="Samantha", rate=163, noise_db=None, sample_rate=SAMPLE_RATE, level_db=0, ringing=False):
        print("  Caller:", phrase, flush=True)
        with tempfile.TemporaryDirectory() as folder:
            aiff, wav = [str(Path(folder) / name) for name in ("voice.aiff", "voice.wav")]
            command = ["say", "-v", voice, "-r", str(rate), "-o", aiff, phrase]
            generated = subprocess.run(command)
            if generated.returncode in (-signal.SIGTRAP, -signal.SIGPIPE):
                print("  Host speech synthesizer stopped before playback. Regenerating the fixture.", flush=True)
                Path(aiff).unlink(missing_ok=True)
                generated = subprocess.run(command)
            generated.check_returncode()
            subprocess.run(["afconvert", "-f", "WAVE", "-d", f"LEI16@{sample_rate}", "-c", "1", aiff, wav], check=True)
            with wave.open(wav) as source:
                pcm = source.readframes(source.getnframes())
        assert len(pcm) > 1000 and max(map(abs, array.array("h", pcm))) > 600, "Speech synthesis produced no audible fixture"
        if noise_db is not None:
            samples = array.array("h", pcm)
            rms = math.sqrt(sum(v * v for v in samples) / len(samples))
            amplitude = math.sqrt(3) * rms / (10 ** (noise_db / 20))
            rng = random.Random(2026)
            pcm = array.array("h", (max(-32768, min(32767, round(v + rng.uniform(-amplitude, amplitude))))
                                    for v in samples)).tobytes()
        if ringing:
            # Model ringtone leakage at the mic. Only a real handset exercises acoustic echo cancellation.
            ringtone = Path(__file__).resolve().parents[2] / "assets/ringtones/DigiEye Gentle.wav"
            with wave.open(str(ringtone)) as src:
                ring_rate = src.getframerate()
                ring = array.array("h", src.readframes(ring_rate))
            speech = array.array("h", pcm)
            # Include a ring before the command and keep it audible through the end of the phrase.
            padded_speech = [0] * sample_rate + list(speech) + [0] * sample_rate
            pcm = array.array("h", (max(-32768, min(32767, v + ring[(i * ring_rate // sample_rate) % len(ring)]))
                                    for i, v in enumerate(padded_speech))).tobytes()
        if level_db:
            gain = 10 ** (level_db / 20)
            pcm = array.array("h", (round(v * gain) for v in array.array("h", pcm))).tobytes()
        # Feed the other end of the guest's virtual microphone. tinyplay blocks
        # until playback drains and uses the same guest clock as Android capture.
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "caller.wav"
            with wave.open(str(path), "wb") as output:
                output.setparams((1, 2, sample_rate, 0, "NONE", ""))
                output.writeframes(bytes(sample_rate // 2) + pcm + bytes(sample_rate // 2))
            guest = "/data/local/tmp/digieye-caller.wav"
            def play(wav):
                self.adb("push", str(wav), guest)
                return subprocess.check_output(
                    [str(SDK / "platform-tools/adb"), "-s", self.serial, "shell", "tinyplay", guest, "-D", "1", "-d", "1"],
                    stderr=subprocess.STDOUT, text=True, timeout=20)
            playback = play(path)
            # Android can keep the HAL at the preceding WebRTC clock while
            # delivering resampled audio to the wake listener. tinyplay refuses
            # an incompatible WAV before playing it. Convert that same recording.
            required = re.search(r"device only supports [<>]= (\d+)Hz", playback)
            if required:
                converted = Path(folder) / "caller-hal.wav"
                subprocess.run(["afconvert", "-f", "WAVE", "-d", "LEI16@" + required[1], "-c", "1",
                                str(path), str(converted)], check=True)
                path = converted
                playback = play(path)
            if "only supports" in playback or "Unable to" in playback:
                raise RuntimeError("The fixture could not play this utterance: " + playback)
            with wave.open(str(path)) as delivered:
                keep_audio("caller", delivered.readframes(delivered.getnframes()), delivered.getframerate())
        return pcm
