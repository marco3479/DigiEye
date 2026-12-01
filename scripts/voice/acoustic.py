"""Compare first spoken turns over WebRTC and saved Android memos with their source audio."""
import array
import json
import math
import os
import re
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

from emulator import Emulator, SAMPLE_RATE
from journeys import eventually


def read_pcm(path):
    # macOS afconvert can write WAVE_FORMAT_EXTENSIBLE even for signed mono PCM.
    data = path.read_bytes()
    if data[:4] != b"RIFF" or data[8:12] != b"WAVE":
        raise ValueError("Expected a WAV recording")
    offset = 12
    while offset + 8 <= len(data):
        tag, size = struct.unpack_from("<4sI", data, offset)
        offset += 8
        if tag == b"fmt ":
            fmt, channels, rate, _, _, bits = struct.unpack_from("<HHIIHH", data, offset)
            if fmt not in (1, 65534) or channels != 1 or rate != SAMPLE_RATE or bits != 16:
                raise ValueError("Expected 48 kHz mono signed PCM")
        if tag == b"data":
            return data[offset:offset + size]
        offset += size + size % 2
    raise ValueError("WAV has no sample data")


def envelope(pcm, rate=SAMPLE_RATE):
    samples = array.array("h", pcm)
    block = rate // 100
    return [math.log1p(math.sqrt(sum(s * s for s in samples[i:i+block]) / block) / 32)
            for i in range(0, len(samples) - block + 1, block)]


def agreement(reference, received, rate=SAMPLE_RATE):
    if not received or max(map(abs, array.array("h", received))) < 128:
        return 0.0
    source, capture = envelope(reference,rate), envelope(received,rate)
    active = [i for i, level in enumerate(source) if level > 1]
    if not active:
        raise ValueError("Synthetic caller is silent")
    source = source[active[0]:active[-1] + 1]
    mean = sum(source) / len(source)
    centered = [v - mean for v in source]
    energy = sum(v * v for v in centered)
    best = 0
    for i in range(len(capture) - len(source) + 1):
        window = capture[i:i+len(source)]
        variance = sum(v * v for v in window) - sum(window) ** 2 / len(window)
        if variance > 0 and energy > 0:
            best = max(best, sum(x*y for x, y in zip(centered, window)) / math.sqrt(energy * variance))
    return round(best, 3)


def capture_memo(phone, folder, index):
    phone.control("Record a memo", True)
    phone.control("Stop and save recording")
    reference = phone.say("The purple umbrella is in the kitchen.", voice="Daniel", noise_db=18)
    phone.control("Stop and save recording", True)
    phone.control("Recording saved on this phone.")
    directory = "files/voice-memos"
    prefs = phone.adb("exec-out", "run-as", "com.digieye", "cat", "shared_prefs/live_workspace.xml")
    name = ET.fromstring(prefs).findtext("string[@name='lastMemo']", "")
    if not re.fullmatch(r"memo-[0-9]+\.m4a", name):
        raise ValueError("Missing saved memo")
    memo = folder / f"recorded-{index}.m4a"
    memo.write_bytes(phone.adb_bytes("exec-out", "run-as", "com.digieye", "cat", directory + "/" + name))
    wav = memo.with_suffix(".wav")
    subprocess.run(["afconvert", "-f", "WAVE", "-d", "LEI16", str(memo), str(wav)], check=True)
    return reference, wav


def main():
    phone = Emulator(os.environ["ANDROID_SERIAL"])
    folder = Path(os.environ["DIGIEYE_TEST_AUDIO_DIR"])
    folder.mkdir(parents=True, exist_ok=True)
    if sys.argv[1:] == ["--fixture"]:
        os.environ["DIGIEYE_TEST_CASE"] = "fixture-microphone"
        phone.disable_host_mic()
        phone.adb("shell", "am", "start", "-n", "com.digieye/.MainActivity")
        phone.control("Conversation", True)
        source, captured = capture_memo(phone, folder, "fixture")
        score = agreement(source, read_pcm(captured))
        print(f"Disposable microphone calibration correlation: {score}", flush=True)
        phone.adb("shell", "am", "force-stop", "com.digieye")
        phone.channel.close()
        return 0 if score >= .80 else 1
    cases = []
    for index in range(1, 6):
        for route in ("first-turn", "memo"):
            case = {"route": route, "trial": index, "passed": False}
            try:
                phone.disable_host_mic()
                phone.adb("shell", "am", "force-stop", "com.digieye")
                phone.adb("shell", "am", "start", "-n", "com.digieye/.MainActivity")
                phone.control("Conversation", True)
                os.environ["DIGIEYE_TEST_CASE"] = f"{route}-{index}"
                if route == "first-turn":
                    existing = set(folder.glob("first-turn-*.wav"))
                    phone.control("Talk to DigiEye", True)
                    phone.control("Listening")
                    reference = phone.say("Create a note titled Silver Garden. Bring fresh bread.")
                    phone.control("End voice session", True)
                    eventually(lambda: set(folder.glob("first-turn-*.wav")) - existing,
                               "Local WebRTC receiver did not finish the recording")
                    wav, = set(folder.glob("first-turn-*.wav")) - existing
                else:
                    reference, wav = capture_memo(phone, folder, index)
                case["recording"] = wav.name
                case["correlation"] = agreement(reference, read_pcm(wav))
                case["passed"] = case["correlation"] >= 0.80
            except Exception as error:
                case["error"] = str(error)
            cases.append(case)
            print(json.dumps(case), flush=True)
            (folder / "acoustic-report.json").write_text(json.dumps(cases, indent=2) + "\n")
    phone.channel.close()
    return 0 if all(c["passed"] for c in cases) else 1


if __name__ == "__main__":
    sys.exit(main())
