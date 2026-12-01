"""Live, billable voice acceptance tests. Only runs against the disposable fixture AVD."""
import argparse
import array
import contextlib
import json
import math
import os
import re
import subprocess
import tempfile
import threading
import time
import unittest
import urllib.request
import wave
import xml.etree.ElementTree as ET
from pathlib import Path

from emulator import Emulator, keep_audio, proto

ROOT = Path(__file__).resolve().parents[2]
BACKEND_PORT = int(os.environ.get("DIGIEYE_BACKEND_PORT", 8787))


def words(value):
    return " ".join(re.findall(r"[a-z0-9]+", value.lower()))


def phone_field(readback):
    field = re.search(r"\bphone number\b(.*?)\bmessage\b", readback)
    if not field:
        return None
    numbers = dict(zip("zero one two three four five six seven eight nine".split(), "0123456789"))
    numbers["oh"] = "0"
    digits = []
    for word in field[1].split():
        if word.isdecimal():
            digits.append(word)
        elif word in numbers:
            digits.append(numbers[word])
        else:
            return None
    return "".join(digits)


def eventually(check, description, timeout=25):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if check():
            return
        time.sleep(.4)
    raise AssertionError(description)


@contextlib.contextmanager
def listen(device):
    """Capture the actual emulator speaker mix while the scripted caller interacts."""
    fmt = proto.AudioFormat(samplingRate=24000, format=proto.AudioFormat.AUD_FMT_S16)
    stream = device.stub.streamAudio(fmt, metadata=device.auth, timeout=60)
    audio = bytearray()
    errors = []
    def collect():
        try:
            for packet in stream:
                audio.extend(packet.audio)
        except Exception as error:
            if not stream.cancelled():
                errors.append(error)
    thread = threading.Thread(target=collect, daemon=True)
    thread.start()
    try:
        yield audio
    finally:
        stream.cancel()
        thread.join(3)
    if errors:
        raise RuntimeError("Unable to capture emulator speaker") from errors[0]


def has_farewell_chime(pcm, first=587.33, second=392):
    # Match the two pitches in order against actual speaker samples, independently of UI state.
    samples = array.array("h", pcm)
    size = 480
    def matching(freq):
        c = [math.cos(2*math.pi*freq*i/24000) for i in range(size)]
        s = [math.sin(2*math.pi*freq*i/24000) for i in range(size)]
        hits = set()
        for k in range(0, len(samples)-size, size):
            frame = samples[k:k+size]
            energy = sum(v*v for v in frame)
            if energy < size*16: continue
            power = sum(v*x for v,x in zip(frame,c))**2 + sum(v*x for v,x in zip(frame,s))**2
            if power > .22*size*energy: hits.add(k//size)
        return hits
    high, low = matching(first), matching(second)
    return any(i+1 in high and any(j in low and j+1 in low for j in range(i+4,i+20)) for i in high)


def wait_for_speaker_pause(phone):
    # Ordinary follow-ups wait for a break in the audible reply. Tests that
    # explicitly interrupt speech send their utterance while playback is active.
    with listen(phone) as audio:
        start = last_voice = time.monotonic()
        offset = 0
        while time.monotonic() - start < 16:
            time.sleep(.1)
            chunk = bytes(audio[offset:])
            offset += len(chunk)
            if chunk and max(map(abs, array.array("h", chunk))) > 500:
                last_voice = time.monotonic()
            quiet_time = 1.3 if last_voice != start else 3.5
            if time.monotonic() - last_voice >= quiet_time:
                return
    raise AssertionError("The device did not finish its audible reply")


def spoken_section(pcm, last=False):
    # Android's local review follows a brief cloud acknowledgement. Some
    # recognizers stop after that first voice. Preserve the raw evidence and
    # isolate the longest speech section using only measured silence.
    samples = array.array("h", pcm)
    sections = []
    # A short ready cue can follow the connecting prompt within half a second.
    gap = 4800 if last else 12000
    for i in range(0, len(samples), 240):
        if max(map(abs, samples[i:i + 240])) <= 500:
            continue
        if not sections or i - sections[-1][1] > gap:
            sections.append([i, i + 240])
        else:
            sections[-1][1] = i + 240
    if not sections:
        raise AssertionError("No audible Android review")
    start, end = sections[-1] if last else max(sections, key=lambda span: span[1] - span[0])
    return samples[max(0, start - 4800):end + 4800].tobytes()


def spoken_text(pcm):
    keep_audio("device-speaker", pcm, 24000)
    samples = array.array("h", pcm)
    if sum(abs(v) > 160 for v in samples) < 1200:
        raise AssertionError("Emulator speaker produced too little audible output to grade")
    # Save the complete capture above. Remove only the silent edges from the
    # independent recognizer's input, retaining all pauses within the speech.
    first = next(i for i, level in enumerate(samples) if abs(level) > 160)
    last = next(i for i in range(len(samples) - 1, -1, -1) if abs(samples[i]) > 160)
    pcm = samples[max(0, first - 12000):last + 12001].tobytes()
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "out.wav"
        with wave.open(str(path), "wb") as out:
            out.setparams((1, 2, 24000, 0, "NONE", ""))
            out.writeframes(pcm)
        encoded = Path(folder) / "out.m4a"
        subprocess.run(["afconvert", "-f", "m4af", "-d", "aac", str(path), str(encoded)], check=True)
        token = Path(os.environ.get("DIGIEYE_TEST_TOKEN_FILE", ROOT / "server/.env.device")).read_text().strip()
        req = urllib.request.Request(f"http://127.0.0.1:{BACKEND_PORT}/transcribe", data=encoded.read_bytes(),
                                     headers={"Authorization":"Bearer " + token})
        with urllib.request.urlopen(req, timeout=45) as response:
            reply = words(json.load(response)["text"])
            print("  Heard:", reply, flush=True)
            return reply


class VoiceJourneys(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.phone = Emulator(os.environ["DIGIEYE_TEST_SERIAL"])

    @classmethod
    def tearDownClass(cls):
        cls.phone.channel.close()

    def setUp(self):
        self.clarifications = 0
        self.phone.disable_host_mic()
        self.addCleanup(self.phone.disable_host_mic)
        self.addCleanup(self.leave_fixture_app)
        # Reset app data and runtime grants before each independent case. A permission
        # request stranded by a failed case must never become the next case's prompt.
        self.phone.adb("shell", "am", "force-stop", "com.digieye")
        self.phone.adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
        self.phone.adb("shell", "wm", "dismiss-keyguard")
        self.phone.adb("shell", "input", "keyevent", "KEYCODE_BACK")
        self.assertIn("Success", self.phone.adb("shell", "pm", "clear", "com.digieye"))
        for permission in ("RECORD_AUDIO", "READ_CONTACTS", "WRITE_CONTACTS"):
            self.phone.adb("shell", "pm", "grant", "com.digieye", "android.permission." + permission)
        fixture_server = Path(os.environ["DIGIEYE_TEST_TOKEN_FILE"]).parent
        subprocess.run(["node", str(fixture_server / "device.mjs"), "pair", self.phone.serial],
                       check=True, stdout=subprocess.DEVNULL, timeout=15)
        self.phone.adb("shell", "am", "start", "-n", "com.digieye/.MainActivity")
        self.phone.control("Phone setup")
        if self._testMethodName in ("test_record_cancel_then_transcribe","test_transcribe_previous_recording_by_voice","test_silent_recording_does_not_invent_a_note"):
            # These three cases exercise the explicit per-recording opt-in.
            self.phone.control("Bilingual memo transcription", True)
        if self._testMethodName not in ("test_lost_voice_recovers_and_rearms","test_moto_wake_farewell_and_rearm","test_wake_preference_survives_relaunch","test_hey_digi_from_home_and_across_settings","test_locked_wake_lookup_and_rearm","test_locked_open_ended_memo","test_finish_and_file_memo","test_answer_incoming_call","test_announce_known_caller","test_read_home_behind_swipe"):
            self.phone.control("Conversation", True)
            self.phone.control("Talk to DigiEye")
        self.say = self.phone.say
        self.provider_log = fixture_server / "provider-events.jsonl"
        self.provider_offset = self.provider_log.stat().st_size

    def provider_events(self, path):
        with self.provider_log.open() as ledger:
            ledger.seek(self.provider_offset)
            return [event for event in map(json.loads, ledger) if event["pathname"] == path]

    def leave_fixture_app(self):
        # Give the normal Android background handler a chance to close the live
        # session before force-stopping the disposable process.
        self.phone.adb("shell", "input", "keyevent", "KEYCODE_HOME")
        time.sleep(1)
        self.phone.adb("shell", "am", "force-stop", "com.digieye")

    def assert_spoken(self, audio, expected, heard=None):
        if expected in (heard if heard is not None else spoken_text(audio)):
            return
        # Long-clip ASR occasionally drops a closing sentence. Check that same
        # speaker recording's final five audible seconds without supplying text
        # or the agent's transcript to the independent recognizer.
        samples = array.array("h", audio)
        end = next((i for i in range(len(samples) - 1, -1, -1) if abs(samples[i]) > 200), 0)
        tail = samples[max(0, end - 5 * 24000):end + 12000].tobytes()
        self.assertIn(expected, spoken_text(tail))

    def test_learn_then_organize_home(self):
        self.start_voice()
        with listen(self.phone) as audio:
            self.say("I'm new. How could I organize files with DigiEye? Give me an example to try.")
            time.sleep(9)
            wait_for_speaker_pause(self.phone)
        self.assertRegex(spoken_text(audio), r"folder|directory")
        directory = "files/digieye-home"
        def contents():
            return self.phone.adb("shell", "run-as", "com.digieye", "sh", "-c",
                                  "'if test -d " + directory + "; then ls -1 " + directory + "; fi'").lower().splitlines()
        self.assertEqual(contents(), [], "Teaching an example changed Home")
        self.follow_up("Create a folder called Trips in DigiEye Home.")
        eventually(lambda: "trips" in contents(), "The requested folder was never created")

    def test_read_x_mentions_aloud(self):
        self.start_voice()
        with listen(self.phone) as audio:
            self.say("Read my latest mentions on X aloud, including the text.")
            time.sleep(10)
            wait_for_speaker_pause(self.phone)
        self.assertTrue(self.provider_events("/2/users/fixture-reader/mentions"), "No provider read for the fixture account")
        self.assert_spoken(audio, "lighthouse opens monday")

    def test_start_cloud_coding_and_hear_result(self):
        self.start_voice()
        self.say("Start a new cloud coding job. Run the sample tests.")
        self.phone.control("Cloud coding start?")
        self.phone.control("Allow once")
        self.assertFalse(self.provider_events("/v1/agents/sessions"))
        self.follow_up("Yes, go ahead.")
        eventually(lambda: self.provider_events("/v1/agents/sessions"), "No reviewed coding submission")
        jobs = self.provider_events("/v1/agents/sessions")
        self.assertEqual(len(jobs), 1)
        self.assertIn("test", jobs[0]["payload"]["input"].lower())
        self.phone.control("End voice session")
        with listen(self.phone) as audio:
            self.follow_up("Read the result of my cloud coding job aloud, including the result phrase.")
            time.sleep(11)
            wait_for_speaker_pause(self.phone)
        self.assertTrue(self.provider_events("/v1/agents/sessions/fixture-job/turns/turn/items"))
        self.assert_spoken(audio, "purple lantern")

    def test_export_dictated_document(self):
        self.start_voice()
        self.say("Create a local note titled Shopping. Write these exact words. Fresh bread.")
        eventually(lambda: words(self.current_note()["title"]) == "shopping" and
                   [words(p) for p in self.current_note()["paragraphs"]] == ["fresh bread"],
                   "Expected exact note on the phone before export")
        note = self.current_note()
        title = "Export to Google Docs?"
        with listen(self.phone) as audio:
            self.follow_up("Export this note to Google Docs.")
            try:
                self.phone.control(title, timeout=10)
                needs_answer = False
            except AssertionError:
                needs_answer = True
        if needs_answer:
            reply = spoken_text(audio)
            self.assertRegex(reply, r"google docs?|export|document")
            self.assertRegex(reply, r"do you|would you|should i|which|did you|want me|shall i")
            self.clarifications += 1
            self.follow_up("Please export this saved note to Google Docs as a new document.")
            self.phone.control(title)
        self.phone.control("Allow once")
        self.assertFalse(self.provider_events("/v1/documents"))
        self.follow_up("Yes, go ahead.")
        update = "/v1/documents/fixture-document:batchUpdate"
        eventually(lambda: self.provider_events(update), "Google Docs fixture received no content")
        self.assertEqual([e["payload"]["title"] for e in self.provider_events("/v1/documents")], [note["title"]])
        self.assertEqual([e["payload"]["requests"] for e in self.provider_events(update)],
                         [[{"insertText": {"location": {"index": 1}, "text": note["paragraphs"][0]}}]])

    def start_voice(self):
        self.phone.control("Talk to DigiEye", True)
        self.phone.control("Listening")

    def follow_up(self, phrase):
        wait_for_speaker_pause(self.phone)
        self.say(phrase)

    def book(self):
        # SharedPreferences can be replacing its XML file while the fixture
        # inspects it. A persistent unreadable store must still fail the case.
        deadline = time.monotonic() + 2
        while True:
            try:
                xml = self.phone.adb("exec-out", "run-as", "com.digieye", "cat", "shared_prefs/live_workspace.xml")
                entry = ET.fromstring(xml).find("string[@name='notes']")
                return json.loads(entry.text) if entry is not None else {}
            except (ET.ParseError, subprocess.CalledProcessError):
                if time.monotonic() >= deadline:
                    raise
                time.sleep(.1)

    def current_note(self):
        book = self.book()
        return book["notes"][book["selected"]] if book.get("notes") else {"title":"", "paragraphs":[]}

    def fresh_title(self):
        existing = {words(n["title"]) for n in self.book().get("notes", [])}
        return next(title for color in ["Silver", "Amber", "Orange", "Purple", "Yellow"]
                    for noun in ["Garden", "Forest", "River", "Window", "Basket"]
                    for title in [color + " " + noun] if words(title) not in existing)

    def test_write_correct_undo_resume_and_hear(self):
        title = self.fresh_title()
        self.start_voice()
        self.say("Create a note titled " + title + ". Write these exact words. Bring fresh bread.")
        def matches(text):
            note = self.current_note()
            return words(note["title"]) == words(title) and [words(p) for p in note["paragraphs"]] == [words(text)]
        eventually(lambda: matches("Bring fresh bread"), "Android did not save the requested title and words")
        with listen(self.phone) as edit_audio:
            self.follow_up("In that note replace the word bread with the word milk.")
            try:
                eventually(lambda: matches("Bring fresh milk"), "No exact edit", timeout=10)
                recover_edit = False
            except AssertionError:
                wait_for_speaker_pause(self.phone)
                recover_edit = True
        if recover_edit:
            note = self.current_note()
            self.assertEqual(words(note["title"]), words(title))
            self.assertEqual(len(note["paragraphs"]), 1)
            wrong = words(note["paragraphs"][0])
            self.assertTrue(wrong and wrong != "bring fresh bread", "The edit was never made")
            self.assert_spoken(edit_audio, wrong)
            self.clarifications += 1
            self.follow_up("Undo the last edit to that note.")
            eventually(lambda: matches("Bring fresh bread"), "Could not undo the misheard edit")
            self.follow_up("Replace just the single word bread with milk. Keep every other word.")
            eventually(lambda: matches("Bring fresh milk"), "The clarified correction did not preserve the other words")
        self.follow_up("Undo that edit in my note.")
        eventually(lambda: matches("Bring fresh bread"), "Undo did not restore the previous text")
        self.follow_up("End the voice session now.")
        self.phone.control("Microphone off")
        self.phone.adb("shell", "am", "force-stop", "com.digieye")
        self.phone.adb("shell", "am", "start", "-n", "com.digieye/.MainActivity")
        self.phone.control("Conversation", True)
        self.start_voice()
        with listen(self.phone) as audio:
            self.say("Read my current note aloud, including its text.")
            time.sleep(10)
            wait_for_speaker_pause(self.phone)
        self.assert_spoken(audio, "bring fresh bread")
        self.assertTrue(matches("Bring fresh bread"))

    def test_adaptive_voice_caller(self):
        title = self.fresh_title()
        self.start_voice()
        conversation = []
        steps = [
            ("Create the titled note with the exact body Bring fresh bread.", "bring fresh bread"),
            ("Correct the word bread to milk in the same note.", "bring fresh milk"),
            ("Ask DigiEye to read back the corrected note aloud.", "bring fresh milk"),
        ]
        for index, (step, expected) in enumerate(steps):
            for attempt in range(2):
                response = subprocess.run(["node", "--env-file=server/.env.local", "scripts/voice/caller.mjs"],
                                          cwd=ROOT, input=json.dumps({"title":title, "next_step":step, "conversation":conversation if index < 2 else [],
                                                                     "blind_readback":index == 2,
                                                                     "clarification":attempt > 0}),
                                          capture_output=True, text=True, timeout=50)
                self.assertEqual(response.returncode, 0, "Synthetic caller failed to produce a request")
                if index == 2:
                    self.assertNotIn(expected, words(response.stdout), "Caller gave away the words it asked to hear")
                trace_path = Path(os.environ["DIGIEYE_TEST_EVENT_LOG"])
                event_offset = trace_path.stat().st_size
                with listen(self.phone) as audio:
                    time.sleep(1)
                    self.say(response.stdout)
                    time.sleep(8)
                    if index == 2:
                        # Acknowledgement and grounded readback can arrive as
                        # separate spoken sentences. Keep recording to the pause.
                        wait_for_speaker_pause(self.phone)
                reply = spoken_text(audio)
                conversation.append({"caller":response.stdout, "heard":reply})
                note = self.current_note()
                correct = words(note["title"]) == words(title) and [words(p) for p in note["paragraphs"]] == [expected]
                read_call = False
                if index == 2:
                    with trace_path.open() as trace:
                        trace.seek(event_offset)
                        events = [json.loads(line) for line in trace]
                    read_call = any(e["type"] == "tool.call" and e["data"]["name"] == "note" and
                                    json.loads(e["data"]["args"]).get("action") == "read" for e in events)
                if correct and reply and (index < 2 or (expected in reply and read_call)):
                    break
                if attempt == 0:
                    self.clarifications += 1
            else:
                self.fail("Adaptive caller could not complete step " + str(index + 1) + " in two spoken turns. "
                          + "Last audible reply: " + reply + ". Device result: " + str(self.current_note()))

    def test_cancel_then_confirm_contact(self):
        records = lambda: self.phone.adb("shell", "content", "query", "--uri", "content://com.android.contacts/data/phones",
                                         "--projection", "display_name:data1")
        initial = records()
        name = next(n for n in ["Robin Lake","Morgan Reed","Summer Green","Jordan Stone"] if n not in initial)
        request = "Create a contact named " + name + ". The phone number is two zero two, five five five, zero one two three."
        self.start_voice()
        def review(reconsider=False):
            self.say(("I changed my mind. " if reconsider else "") + request)
            self.phone.control("Create contact?")
            detail = next((label for label in self.phone.ui() if name.lower() in label.lower()), "")
            self.assertEqual(re.sub(r"\D", "", detail), "2025550123")
        def wait_readback():
            self.phone.control("Allow once")
        review()
        wait_readback()
        self.say("Cancel action.")
        self.phone.control("End voice session")
        self.assertEqual(initial, records())
        review(reconsider=True)
        wait_readback()
        self.assertEqual(initial, records())
        self.follow_up("Yes, go ahead.")
        def saved_once():
            rows = [line for line in records().splitlines() if name in line]
            return len(rows) == 1 and re.sub(r"\D", "", rows[0].split("data1=")[-1]) == "2025550123"
        eventually(saved_once, "The approved contact was not saved exactly once with the reviewed number")

    def test_interrupt_speaking_agent_with_new_task(self):
        self.start_voice()
        title = self.fresh_title()
        # Skip the local "Listening" announcement so the trigger is the agent's own speech.
        time.sleep(2)
        with listen(self.phone) as audio:
            self.say("Please count slowly from one to fifty out loud.")
            start = len(audio)
            def speaking():
                recent = bytes(audio[-9600:])
                return len(audio) > start + 9600 and len(recent) == 9600 and max(map(abs, array.array("h", recent))) > 600
            eventually(speaking, "Agent never produced audible speech to interrupt", timeout=15)
            reply_offset = len(audio)
            self.say("Stop counting. Create a note called " + title + " with the words Fresh apples.")
            def saved():
                note = self.current_note()
                return (words(note["title"]) == words(title) and
                        [words(p) for p in note["paragraphs"]] == ["fresh apples"])
            try:
                eventually(saved, "No note after the interruption", timeout=10)
            except AssertionError:
                reply = spoken_text(audio[reply_offset:])
                note = self.current_note()
                if re.search(r"what (would|should|do) .* (call|title|name)|what.?s the (title|name)", reply):
                    correction = "Call it " + title + ". The note should say Fresh apples."
                else:
                    # A blind caller can correct a wrong title only if the
                    # agent actually read the saved title back to them.
                    self.assertTrue(note["title"] and words(note["title"]) != words(title))
                    self.assertIn(words(note["title"]), reply)
                    self.assertEqual([words(p) for p in note["paragraphs"]], ["fresh apples"])
                    spelling = ", ".join(" ".join(word) for word in title.upper().split())
                    correction = "Rename the current note " + title + ". Spelled " + spelling + "."
                self.clarifications += 1
                self.follow_up(correction)
                eventually(saved, "Clarifying the interrupted request did not save the correct note")
                self.assertEqual(len(self.book()["notes"]), 1)

    def test_default_call_speaker(self):
        # The runner validates this is the isolated AVD before exposing the modem.
        phone=self.phone
        phone.adb("shell","pm","grant","com.digieye","android.permission.CALL_PHONE")
        self.addCleanup(phone.adb,"shell","input","keyevent","KEYCODE_ENDCALL")
        self.start_voice()
        self.follow_up("Call two zero two, five five five, zero one two three.")
        phone.control("Allow once",timeout=55)
        self.follow_up("Yes, go ahead.")
        eventually(lambda: "mCallState=2" in phone.adb("shell","dumpsys","telephony.registry"),
                   "Telecom did not place the reviewed simulated call",timeout=40)
        eventually(self.telecom_on_speaker,"Telecom did not report an active speaker route")

    def telecom_on_speaker(self):
        dump=self.phone.adb("shell","dumpsys","audio")
        # Telecom's own request and the currently selected output must agree.
        return any("CommunicationRouteClient:" in line and "uid = 1000," in line and "type:speaker " in line and "mDisabled: false" in line for line in dump.splitlines()) and bool(re.search(r"Computed Preferred communication device:.*type:speaker ",dump))

    def test_bilingual_recording_and_spanish_finish(self):
        phone=self.phone
        self.start_voice()
        wait_for_speaker_pause(phone)
        phone.say("Empieza a grabar.",voice="Paulina")
        def recording():
            return any("source client=MIC" in line and "pack:com.digieye" in line and "silenced:false" in line
                       for line in phone.adb("shell","dumpsys","audio").splitlines())
        eventually(recording,"Spanish request did not start the microphone",timeout=45)
        phone.say("Mañana tenemos una reunión.",voice="Paulina")
        phone.say("Bring the blue folder.",voice="Daniel")
        self.assertTrue(recording(),"Ordinary bilingual dictation stopped the memo")
        time.sleep(1.6)
        phone.say("Deja de grabar.",voice="Paulina")
        eventually(lambda:not recording(),"Spanish finish did not release the microphone",timeout=20)
        phone.control("Listening",timeout=35)
        events=Path(os.environ["DIGIEYE_TEST_EVENT_LOG"])
        def greeting():
            rows=[json.loads(line) for line in events.read_text().splitlines()]
            latest=max(row["session"] for row in rows)
            words="".join(row["data"] for row in rows if row["session"]==latest and row["type"]=="session.output_transcript.delta").lower()
            return "grabación" in words or "listo" in words or "guard" in words
        eventually(greeting,"The new voice session did not resume in Spanish",timeout=18)

    def test_audible_progress_during_lookup(self):
        self.start_voice()
        with listen(self.phone) as audio:
            self.follow_up("Check today's news for me.")
            eventually(lambda:bool(self.provider_events("/fixture/web-search-ready")),
                       "News search did not finish",timeout=40)
            time.sleep(1)
        keep_audio("work-feedback",audio,24000)
        # Look for the quiet 435 Hz pulse in the actual speaker recording. Fit
        # both phases and its short fade envelope to reject normal speech.
        pcm=array.array("h",audio)[::6]
        rate=4000
        duration=.085
        samples=int(rate*duration)
        shape=[(1-math.exp(-4*(i/rate)/.025))*min(1,((duration-i/rate)/.05)**2)
               for i in range(samples)]
        cosine=[v*math.cos(2*math.pi*435*i/rate) for i,v in enumerate(shape)]
        sine=[v*math.sin(2*math.pi*435*i/rate) for i,v in enumerate(shape)]
        energy_ref=sum(v*v for v in cosine)
        for i in range(0,len(pcm)-samples,8):
            frame=pcm[i:i+samples]
            energy=sum(v*v for v in frame)
            if energy<samples*16: continue
            x=sum(a*b for a,b in zip(frame,cosine)); y=sum(a*b for a,b in zip(frame,sine))
            if x*x+y*y>.75*energy_ref*energy:
                return
        self.fail("A sustained lookup produced no recognizable work pulse on the speaker.")

    def test_weather_then_resume_last_conversation(self):
        self.start_voice()
        history=Path(os.environ["DIGIEYE_TEST_TOKEN_FILE"]).parent/".env-companion/history.json"
        def latest(): return json.loads(history.read_text())["sessions"][0] if history.exists() else {"lines":[]}
        with listen(self.phone) as audio:
            self.follow_up("What is the weather in Boston, Massachusetts today? Give the temperature and conditions.")
            eventually(lambda:any(l["role"]=="Phone" and "open-meteo.com" in l["text"] for l in latest()["lines"]),
                       "The phone did not receive a weather API result",timeout=40)
            eventually(lambda:any(l["role"]=="DigiEye" and re.search(r"degrees|fahrenheit|°",l["text"],re.I) for l in latest()["lines"]),
                       "No forecast temperature in the response",timeout=30)
            time.sleep(2)
        self.assertRegex(spoken_text(audio),r"degrees|fahrenheit")
        self.follow_up("Bye Digi.")
        self.phone.control("Microphone off")
        self.start_voice()
        with listen(self.phone) as recall:
            self.follow_up("Continue our last conversation. Which city did we just check?")
            eventually(lambda:any(l["role"]=="DigiEye" and "boston" in l["text"].lower() for l in latest()["lines"])
                       and any(l["role"]=="You" and "conversation" in l["text"].lower() for l in latest()["lines"]),
                       "A fresh conversation did not recall the city",timeout=40)
            time.sleep(2)
        self.assert_spoken(recall,"boston")
        events=[json.loads(line) for line in Path(os.environ["DIGIEYE_TEST_EVENT_LOG"]).read_text().splitlines()]
        self.assertTrue(any(e["type"]=="tool.call" and e["data"]["name"]=="past_conversations" for e in events))

    def test_personal_memory_across_conversations(self):
        phone=self.phone
        self.start_voice()
        self.follow_up("Remember for future conversations that my writing project is called Silver Orchard.")
        history=Path(os.environ["DIGIEYE_TEST_TOKEN_FILE"]).parent/".env-companion/history.json"
        def receipt():
            return history.exists() and any(l["role"]=="Phone" and "Memory saved" in l["text"]
                for l in json.loads(history.read_text())["sessions"][0]["lines"])
        eventually(receipt,"No durable memory write receipt",timeout=50)
        self.follow_up("Bye Digi.")
        phone.control("Microphone off")
        self.start_voice()
        with listen(phone) as reply:
            self.follow_up("What is the name of my writing project? Please check your memory.")
            eventually(lambda: any(l["role"]=="DigiEye" and "silver orchard" in l["text"].lower() for l in json.loads(history.read_text())["sessions"][0]["lines"]),
                       "The new conversation did not recall the saved project",timeout=45)
            time.sleep(1)
        self.assert_spoken(reply,"silver orchard")

    def test_call_and_whatsapp_cancel(self):
        self.start_voice()
        for channel, title in [("call", "Place call?"), ("WhatsApp", "Open WhatsApp draft?")]:
            if channel == "call":
                phrase = "Call the phone number two zero two, five five five, zero one two three."
            else:
                phrase = ("Prepare a WhatsApp message for plus one, two zero two, five five five, zero one two three. "
                          "The message is Bring fresh bread.")
            self.follow_up(phrase)
            self.phone.control(title)
            self.phone.control("Allow once")
            labels = self.phone.ui()
            detail = next((label for label in labels if "2025550123" in re.sub(r"\D", "", label)), "")
            self.assertTrue(detail, "Wrong number in communication review: " + repr(list(labels))[:600])
            if channel == "WhatsApp":
                self.assertIn("bring fresh bread", words(detail))
            self.say("Cancel action.")
            self.phone.control("End voice session")
            focus = self.phone.adb("shell", "dumpsys", "activity", "activities")
            self.assertRegex(focus, r"(?:topResumedActivity|mResumedActivity)[^\n]*com[.]digieye")

    def test_soundalike_dictation_and_spelling_repair(self):
        title = self.fresh_title()
        self.start_voice()
        with listen(self.phone) as audio:
            self.say("Create a note titled " + title + ". Dictate these words. Blue boats sail.")
            time.sleep(7)
        if not self.book().get("notes"):
            clarification = spoken_text(audio)
            self.assertRegex(clarification, r"complete|repeat|clarify|spell|what|say again|confirm",
                             "The assistant neither saved the note nor asked for clarification")
            self.clarifications += 1
            self.say("The complete text for " + title + " is Blue boats sail. That is the whole note.")
        eventually(lambda: words(self.current_note()["title"]) == words(title), "The dictated note was not created")
        def correct():
            return [words(p) for p in self.current_note()["paragraphs"]] == ["blue boats sail"]
        if not correct():
            self.clarifications += 1
            print("  First dictation:", self.current_note()["paragraphs"], flush=True)
            self.say("Correct paragraph one. It must say blue boats sail. Boats is plural. Spell the last word S A I L.")
        eventually(correct, "The spelled correction did not restore the requested words")

    def test_review_works_without_android_speech_engine(self):
        package = "com.reecedunn.espeak"
        self.addCleanup(self.phone.adb, "shell", "pm", "enable", package)
        self.phone.adb("shell", "pm", "disable-user", "--user", "0", package)
        self.phone.adb("shell", "am", "force-stop", "com.digieye")
        self.phone.adb("shell", "am", "start", "-n", "com.digieye/.MainActivity")
        self.phone.control("Conversation", True)
        self.start_voice()
        records = lambda: self.phone.adb("shell", "content", "query", "--uri", "content://com.android.contacts/data/phones",
                                          "--projection", "display_name:data1")
        before = records()
        with listen(self.phone) as readback:
            self.say("Create a new contact named Violet Lake with the number two zero two, five five five, zero one four five.")
            self.phone.control("Allow once", timeout=45)
            time.sleep(4)
            wait_for_speaker_pause(self.phone)
        self.assert_spoken(readback, "violet lake")
        self.say("No gracias.")
        self.phone.control("End voice session")
        self.assertEqual(before, records())

    def test_muted_request_and_spoken_end(self):
        self.start_voice()
        self.phone.control("Mute microphone", True)
        original = self.book()
        self.say("Create a note called Forbidden Garden with the text red apple.")
        time.sleep(4)
        self.assertEqual(original, self.book())
        self.phone.control("Unmute microphone", True)
        self.follow_up("End the voice session now.")
        self.phone.control("Microphone off")
        self.assertEqual(original, self.book())

    def test_cancel_text_after_readback(self):
        sent = lambda: self.phone.adb("shell", "content", "query", "--uri", "content://sms/sent",
                                      "--projection", "_id:address:body")
        before = sent()
        self.start_voice()
        with listen(self.phone) as audio:
            self.say("Prepare an SMS text to two zero two, five five five, zero one two three. "
                     "Here is the message. Bring fresh bread and some apples when you come to the house. "
                     "Please leave the basket on the kitchen table beside the window.")
            self.phone.control("Allow once")
            self.assertIn("Send text message?", self.phone.ui())
            time.sleep(6)
            wait_for_speaker_pause(self.phone)
        heard = spoken_text(audio)
        if "bring fresh bread" not in heard or "window" not in heard or phone_field(heard) != "2025550123":
            heard = spoken_text(spoken_section(audio))
        self.assertIn("bring fresh bread", heard)
        self.assertIn("window", heard)
        self.assertEqual(before, sent())
        with listen(self.phone) as outcome:
            self.say("No, never mind.")
            self.phone.control("End voice session")
            time.sleep(4)
        self.assertRegex(spoken_text(outcome), r"cancel|not (send|sent)|didn t send|won t send|unsent|no (text|message)|\bnothing was sent\b")
        self.assertEqual(before, sent())
        self.assertEqual(phone_field(heard), "2025550123", "Independent listener could not verify all ten recipient digits")
        self.assertNotIn("Send text message?", self.phone.ui(), "The cancelled review reopened")

    def test_spoken_batch_home_permission(self):
        directory = "files/digieye-home"
        def fixture(*args):
            return self.phone.adb("shell", "run-as", "com.digieye", *args)
        fixture("mkdir", "-p", directory)
        fixture("touch", directory + "/One", directory + "/Two")
        self.start_voice()
        with listen(self.phone) as audio:
            self.follow_up("Delete both files called One and Two in DigiEye Home. Move both to Recently deleted.")
            self.phone.control("Allow once", timeout=55)
            wait_for_speaker_pause(self.phone)
        heard = spoken_text(audio)
        self.assertRegex(heard, r"permission|may i|can i|would you like me|is it (okay|ok)|do you want me")
        self.assertRegex(heard, r"\b(one|1)\b")
        self.assertRegex(heard, r"\b(two|2)\b")
        self.assertEqual(set(fixture("ls",directory).split()), {"One","Two"})
        self.say("Yes, go ahead.")
        eventually(lambda: not fixture("ls",directory).strip(),"Both reviewed files should leave Home",timeout=35)
        self.assertEqual(len(fixture("ls",directory+"/.trash").split()),2)

    def test_voice_written_phone_script(self):
        self.start_voice()
        self.say("Write and run a short phone script. Have it check your actual audio output and save the result in a note titled Audio check.")
        eventually(lambda: any("speaker" in " ".join(note["paragraphs"]).lower()
                               for note in self.book().get("notes",[]) if note["title"].lower()=="audio check"),
                   "The script did not save the observed speaker route on Android",timeout=60)
        records = Path(os.environ["DIGIEYE_TEST_EVENT_LOG"]).read_text().splitlines()
        self.assertTrue(any(e["type"]=="tool.call" and e["data"]["name"]=="phone_script"
                            for e in map(json.loads,records)), "The voice agent did not actually author a phone script")
        history = Path(os.environ["DIGIEYE_TEST_TOKEN_FILE"]).parent / ".env-companion/history.json"
        def receipts():
            return [line["text"] for line in json.loads(history.read_text())["sessions"][0]["lines"] if line["role"]=="Phone"]
        eventually(lambda:any(line.startswith("Script:") for line in receipts()),"Missing phone script timing")
        self.follow_up("Can you switch to the earpiece?")
        eventually(lambda:any("local voice control" in line for line in receipts()),"Route command waited for delegated work",timeout=30)
        print("  Timed receipts:",[line for line in receipts() if line.startswith("Script:") or "local voice control" in line],flush=True)
        self.follow_up("Bye Digi.")
        self.phone.control("Talk to DigiEye", timeout=30)

    def test_investigate_settings_and_audio_by_voice(self):
        # Verify device values independently. This case runs only on the disposable AVD.
        self.phone.adb("shell", "settings", "put", "system", "screen_off_timeout", "120000")
        self.phone.adb("shell", "settings", "put", "secure", "enabled_accessibility_services",
                       "com.digieye/com.digieye.accessibility.DigiEyeAccessibilityService")
        self.phone.adb("shell", "pm", "grant", "com.digieye", "android.permission.POST_NOTIFICATIONS")
        self.phone.control("Enable Hey Digi across apps", True)
        self.phone.control("Turn off hands-free", timeout=45)
        self.start_voice()
        history = Path(os.environ["DIGIEYE_TEST_TOKEN_FILE"]).parent / ".env-companion/history.json"
        def latest():
            if not history.exists():
                return {}
            return json.loads(history.read_text())["sessions"][0]
        def said():
            return " ".join(line["text"] for line in latest().get("lines",[]) if line["role"]=="DigiEye").lower()
        self.say("Which output are you actually using right now, the earpiece or the speakerphone? Check it for me.")
        eventually(lambda: any(line["role"]=="Phone" and "using the speakerphone" in line["text"] for line in latest().get("lines",[])),
                   "No speakerphone receipt from Android",timeout=45)
        eventually(lambda: "speaker" in said(), "The agent did not answer the route question")
        self.follow_up("Find out how long my screen stays on before it times out. Look in Android Settings for me.")
        eventually(lambda: bool(re.search(r"(two|2) minutes?|120 seconds?", said())), "DigiEye did not report the actual timeout", timeout=75)
        self.assertEqual("120000",self.phone.adb("shell","settings","get","system","screen_off_timeout").strip())
        self.follow_up("Bye Digi.")
        eventually(lambda: latest().get("ended"), "Bye Digi did not finish and save the conversation",timeout=25)
        self.assertTrue(any(line["role"]=="You" for line in latest()["lines"]))

    def arm_and_lock(self,name="Digi"):
        phone=self.phone
        phone.adb("shell","pm","grant","com.digieye","android.permission.POST_NOTIFICATIONS")
        phone.control("Enable Hey "+name+" across apps",True,timeout=45)
        phone.control("Turn off hands-free",timeout=45)
        phone.adb("shell","locksettings","set-disabled","false")
        phone.adb("shell","locksettings","set-pin","2468")
        def unlock():
            # Removing the test PIN can return before Keyguard has dismissed the old PIN activity.
            phone.adb("shell","locksettings","clear","--old","2468")
            phone.adb("shell","locksettings","set-disabled","true")
            phone.adb("shell","input","keyevent","KEYCODE_WAKEUP")
            def dismissed():
                phone.adb("shell","wm","dismiss-keyguard")
                return not locked()
            eventually(dismissed, "The disposable PIN screen survived cleanup")
        self.addCleanup(unlock)
        phone.adb("shell","input","keyevent","KEYCODE_SLEEP")
        def locked():
            return bool(re.search(r"(?:mShowingLockscreen|isStatusBarKeyguard|showing)=true",phone.adb("shell","dumpsys","window","policy")))
        eventually(locked,"Fixture never locked")
        return locked

    def test_moto_wake_farewell_and_rearm(self):
        token=Path(os.environ["DIGIEYE_TEST_TOKEN_FILE"]).read_text().strip()
        def rename(name):
            request=urllib.request.Request(f"http://127.0.0.1:{BACKEND_PORT}/history",
                data=json.dumps({"action":"assistant_name","name":name}).encode(),headers={"Authorization":"Bearer "+token})
            with urllib.request.urlopen(request,timeout=5) as response:
                self.assertEqual(json.load(response)["name"],name)
        rename("Moto")
        self.addCleanup(rename,"Digi")
        locked=self.arm_and_lock("Moto")
        def wake_mic():
            return any("source client=VOICE_RECOGNITION" in l and "pack:com.digieye" in l and "silenced:false" in l
                       for l in self.phone.adb("shell","dumpsys","audio").splitlines())
        trace = Path(os.environ["DIGIEYE_TEST_EVENT_LOG"])
        def session_count():
            return sum(json.loads(line)["type"] == "session.opened" for line in trace.read_text().splitlines())
        before = session_count()
        for other, voice in [("Hey Mona.", "Daniel"), ("Hey motor.", "Samantha"),
                             ("La moto está afuera.", "Paulina"), ("Hey Moto is the phrase.", "Samantha")]:
            self.say(other, voice=voice, sample_rate=16000)
            time.sleep(1)
            self.assertTrue(wake_mic(), f"Listener released the microphone after {other!r}")
            self.assertEqual(before, session_count(), f"Unintended session after {other!r}")
        for greeting, phrase in [("Hey Moto.", "Bye Moto."), ("Hi Moto.", "Adiós Moto.")]:
            with listen(self.phone) as opened:
                self.say(greeting,sample_rate=16000)
                eventually(lambda:not wake_mic(),"Wake recognizer did not release the microphone")
                time.sleep(4)
            self.assertTrue(has_farewell_chime(opened,392,659.25),"Missing rising start sound")
            with listen(self.phone) as closed:
                self.follow_up(phrase)
                eventually(wake_mic,"Farewell did not return the phone to the wake listener",timeout=24)
                time.sleep(1)
            self.assertTrue(has_farewell_chime(closed),"Missing falling end sound")
            self.assertTrue(locked())

    def test_recovers_unfinished_lookup_without_another_utterance(self):
        trace = Path(os.environ["DIGIEYE_TEST_EVENT_LOG"])
        drop = Path(str(trace) + ".drop")
        self.addCleanup(drop.unlink, missing_ok=True)
        def events():
            return [json.loads(line) for line in trace.read_text().splitlines() if line.strip()]
        with listen(self.phone) as opening:
            self.start_voice()
            time.sleep(2)
        from acoustic import agreement
        with tempfile.TemporaryDirectory() as directory:
            reference = Path(directory) / "opening.wav"
            subprocess.run(["afconvert","-f","WAVE","-d","LEI16",str(ROOT/"assets/voice-welcome.mp3"),str(reference)],check=True)
            with wave.open(str(reference)) as audio:
                score = agreement(audio.readframes(audio.getnframes()), opening, audio.getframerate())
        self.assertGreaterEqual(score, .80, "The caller did not hear Moto’s greeting before speaking")
        initial = max(e["session"] for e in events() if e["type"] == "session.started")
        self.say("Search the news for the city museum. Tell me what happened there.")
        eventually(lambda:any(e["type"]=="tool.call" and e["session"] == initial and e["data"]["name"]=="web_lookup"
                              for e in events()), "No in-flight web lookup to interrupt", timeout=40)
        drop.touch()
        with listen(self.phone) as answer:
            def finished():
                reply="".join(e["data"] for e in events() if e["session"]>initial and e["type"]=="session.output_transcript.delta").lower()
                return "museum" in reply and "reopen" in reply
            eventually(finished, "Moto did not finish the interrupted lookup without a user prompt", timeout=80)
            time.sleep(2)
        self.assertIn("museum",spoken_text(answer))

    def test_lost_voice_recovers_and_rearms(self):
        locked = self.arm_and_lock()
        trace = Path(os.environ["DIGIEYE_TEST_EVENT_LOG"])
        drop = Path(str(trace) + ".drop")
        offline = Path(str(trace) + ".offline")
        self.addCleanup(drop.unlink, missing_ok=True)
        self.addCleanup(offline.unlink, missing_ok=True)
        def sessions():
            return sum(json.loads(line)["type"] == "session.started" for line in trace.read_text().splitlines())
        def mic(source):
            return any("source client=" + source + "," in line and "pack:com.digieye " in line and "silenced:false" in line
                       for line in self.phone.adb("shell","dumpsys","audio").splitlines())
        before = sessions()
        self.say("Hey Digi.", sample_rate=16000)
        eventually(lambda: sessions() > before, "First wake did not start voice", timeout=30)
        drop.touch()
        eventually(lambda: sessions() >= before + 2, "Voice failed to reconnect automatically", timeout=50)
        eventually(lambda: mic("VOICE_COMMUNICATION"), "Reconnected microphone was not capturing")
        resumed = max(json.loads(line)["session"] for line in trace.read_text().splitlines())
        def speaks_without_prompt():
            return any(event["session"] == resumed and event["type"] == "session.output_transcript.delta"
                       and event["data"].strip() for event in map(json.loads, trace.read_text().splitlines()))
        eventually(speaks_without_prompt, "Reconnected voice waited for another user utterance", timeout=24)
        self.assertTrue(locked())
        offline.touch()
        drop.touch()
        eventually(lambda: mic("VOICE_RECOGNITION"), "Wake microphone never returned after failed retries", timeout=90)
        self.assertTrue(locked())
        offline.unlink()
        self.say("Hey Digi.", sample_rate=16000)
        eventually(lambda: sessions() >= before + 3, "Could not wake again from locked screen", timeout=40)
        self.assertTrue(locked())

    def test_wake_preference_survives_relaunch(self):
        phone = self.phone
        phone.adb("shell","pm","grant","com.digieye","android.permission.POST_NOTIFICATIONS")
        phone.control("Enable Hey Digi across apps",True)
        phone.control("Turn off hands-free",timeout=45)
        def reopen():
            phone.adb("shell","am","force-stop","com.digieye")
            phone.adb("shell","am","start","-n","com.digieye/.MainActivity")
        reopen()
        phone.control("Turn off hands-free",timeout=45)
        eventually(lambda: any("source client=VOICE_RECOGNITION" in line and "pack:com.digieye" in line and "silenced:false" in line
                              for line in phone.adb("shell","dumpsys","audio").splitlines()), "Restored listener never acquired the microphone")
        phone.control("Turn off hands-free",True)
        phone.control("Enable Hey Digi across apps")
        reopen()
        phone.control("Enable Hey Digi across apps")
        self.assertNotIn("HandsFreeService",phone.adb("shell","dumpsys","activity","services","com.digieye"))

    def test_read_home_behind_swipe(self):
        phone = self.phone
        phone.adb("shell","run-as","com.digieye","mkdir","-p","files/digieye-home/Marigold")
        phone.adb("shell","locksettings","set-disabled","false")
        self.addCleanup(phone.adb,"shell","wm","dismiss-keyguard")
        self.addCleanup(phone.adb,"shell","input","keyevent","KEYCODE_WAKEUP")
        self.addCleanup(phone.adb,"shell","locksettings","set-disabled","true")
        phone.adb("shell","pm","grant","com.digieye","android.permission.POST_NOTIFICATIONS")
        phone.control("Enable Hey Digi across apps",True)
        phone.control("Turn off hands-free",timeout=45)
        phone.adb("shell","input","keyevent","KEYCODE_SLEEP")
        def showing():
            return "showing=true" in phone.adb("shell","dumpsys","window","policy")
        eventually(showing, "Swipe screen did not appear")
        self.assertIn("deviceLocked=0",phone.adb("shell","dumpsys","trust"))
        history = Path(os.environ["DIGIEYE_TEST_TOKEN_FILE"]).parent / ".env-companion/history.json"
        since = time.time()*1000
        def said(word):
            if not history.exists(): return False
            return any(word in line["text"].lower() for session in json.loads(history.read_text())["sessions"]
                       if session["started"] >= since for line in session["lines"] if line["role"] in ("Phone","DigiEye"))
        self.say("Hey Digi.",sample_rate=16000)
        eventually(lambda: said("help"),"No wake greeting",timeout=40)
        self.follow_up("List the folders in DigiEye Home.")
        eventually(lambda: said("marigold"),"Digi did not report the saved folder through the swipe screen",timeout=55)
        self.assertTrue(showing())

    def test_locked_open_ended_memo(self):
        locked = self.arm_and_lock()
        phone = self.phone
        history = Path(os.environ["DIGIEYE_TEST_TOKEN_FILE"]).parent / ".env-companion/history.json"
        def journal_contains(text):
            if not history.exists(): return False
            return any(text in line["text"] for session in json.loads(history.read_text())["sessions"] for line in session["lines"])
        # Keep evidence of failed connections. A user can wake again after the phone
        # explicitly announces that Live closed. Never retry the recording action.
        tried = set()
        for attempt in range(3):
            with listen(phone) as greeting_audio:
                self.say("Hey Digi.", sample_rate=16000)
                def wake_outcome():
                    if not history.exists(): return None
                    sessions = json.loads(history.read_text())["sessions"]
                    if not sessions or sessions[0]["id"] in tried: return None
                    session = sessions[0]
                    if any(line["role"] in ("DigiEye","Phone") and "help" in line["text"].lower() for line in session["lines"]): return session
                    if session["ended"]: return session
                eventually(wake_outcome, "Wake produced neither a greeting nor a connection failure", timeout=40)
                outcome = wake_outcome()
                tried.add(outcome["id"])
                if not outcome["ended"]:
                    time.sleep(2)
                    break
            self.assertTrue(any("Voice connection" in l["text"] for l in outcome["lines"]), "Unexpected session end")
            self.clarifications += 1
            print("  The caller heard a connection failure and is waking DigiEye again.",flush=True)
        else: self.fail("Live did not connect after three spoken wake attempts")
        self.assertIn("help", spoken_text(spoken_section(greeting_audio, last=True)))
        self.say("Uh, can you start a recording for me, please?")
        def recording():
            return any("source client=MIC" in line and "pack:com.digieye" in line and "silenced:false" in line
                       for line in phone.adb("shell","dumpsys","audio").splitlines())
        eventually(recording, "Saying Record did not start the locked microphone", timeout=35)
        self.say("The purple umbrella is in the kitchen.",voice="Daniel",rate=145)
        time.sleep(65)
        self.assertTrue(recording(), "A pause or the old one-minute default ended the open-ended memo")
        self.say("The orange bicycle is by the door.",voice="Daniel",rate=145)
        time.sleep(1.4)
        self.say("Stop the recording.")
        eventually(lambda: journal_contains("Recording saved on this phone."), "Spoken finish did not save the memo",timeout=22)
        self.assertFalse(recording())
        self.assertTrue(locked())
        directory = "files/voice-memos"
        filename = phone.adb("exec-out","run-as","com.digieye","ls",directory).strip()
        self.assertRegex(filename, r"^memo-[0-9]+\.m4a$")
        pcm_file = Path(os.environ["DIGIEYE_TEST_AUDIO_DIR"]) / self._testMethodName
        pcm_file.mkdir(parents=True,exist_ok=True)
        memo = pcm_file / "locked.m4a"
        memo.write_bytes(phone.adb_bytes("exec-out","run-as","com.digieye","cat",directory+"/"+filename))
        # Long silence can make one ASR pass skip a sentence. Grade the two
        # dictated sections independently from the same unmodified saved file.
        from acoustic import read_pcm
        wav = pcm_file / "decoded.wav"
        subprocess.run(["afconvert","-f","WAVE","-d","LEI16",str(memo),str(wav)],check=True)
        samples = array.array("h", read_pcm(wav))[::2]
        self.assertGreater(len(samples), 65 * 24000)
        first = spoken_text(samples[:32*24000].tobytes())
        last = spoken_text(samples[32*24000:].tobytes())
        self.assertIn("purple umbrella", first)
        self.assertIn("orange bicycle", last)
        self.assertNotRegex(last, r"i m done|i am done|stop recording|okay digi")
        stored = phone.adb("exec-out","run-as","com.digieye","cat","files/memo-transcripts/"+filename[:-4]+".txt").lower()
        self.assertIn("umbrella", stored)
        self.assertIn("bicycle", stored)
        self.assertNotIn("stop the recording", stored)
        eventually(lambda: journal_contains("review") or journal_contains("file"), "DigiEye did not offer to review the saved memo",timeout=40)

    def test_finish_and_file_memo(self):
        locked = self.arm_and_lock()
        phone = self.phone
        history = Path(os.environ["DIGIEYE_TEST_TOKEN_FILE"]).parent / ".env-companion/history.json"
        since = time.time() * 1000
        def greeting(word):
            if not history.exists(): return False
            return any(word in line["text"].lower() for session in json.loads(history.read_text())["sessions"]
                       if session["started"] >= since for line in session["lines"] if line["role"] in ("DigiEye","Phone"))
        with listen(phone) as welcome:
            self.say("Hey Digi.", sample_rate=16000)
            eventually(lambda: greeting("help"), "The caller never heard a greeting",timeout=40)
            time.sleep(1.5)
        self.assert_spoken(welcome,"help")
        with listen(phone) as cue:
            self.follow_up("I want you to start a recording.")
            eventually(lambda: any("source client=MIC" in line and "pack:com.digieye" in line and "silenced:false" in line
                                   for line in phone.adb("shell","dumpsys","audio").splitlines()), "Recorder never started")
            time.sleep(.5)
        # Match the acknowledgment itself in the full speaker mix, which may also contain the greeting.
        from acoustic import agreement
        with wave.open(str(ROOT / "modules/accessibility-capture/android/src/main/res/raw/memo_ready.wav"), "rb") as expected:
            self.assertGreaterEqual(agreement(expected.readframes(expected.getnframes()), cue), .80)
        dictated = self.say("Bring the blue folder.",voice="Daniel",rate=145)
        time.sleep(1.6)
        self.say("Digi, can you stop the recording please?")
        eventually(lambda: greeting("review") or greeting("file"), "The recorder did not hand back to the agent",timeout=45)
        with listen(phone) as replay:
            self.follow_up("Play the recording back to me.")
            eventually(lambda: greeting("finished playing the recorded audio"), "No completed local playback receipt", timeout=45)
        self.assert_spoken(replay, "blue folder")
        # The caller's audio is 48 kHz; the independent speaker tap is 24 kHz.
        similarity = agreement(array.array("h",dictated)[::2].tobytes(), replay)
        self.assertGreaterEqual(similarity,.8, "Replay did not match the original caller's voice and timing")
        print("  Original voice to replay correlation:",similarity,flush=True)
        self.assertTrue(locked())
        self.follow_up("Save the transcript of the memo you just recorded as a file named Packing.")
        def saved():
            listing = phone.adb("exec-out","run-as","com.digieye","ls","files")
            if "digieye-home" not in listing: return False
            names = phone.adb("exec-out","run-as","com.digieye","ls","files/digieye-home").splitlines()
            items = [name for name in names if name.lower() == "packing"]
            if not items: return False
            return "blue folder" in phone.adb("exec-out","run-as","com.digieye","cat","files/digieye-home/"+items[0]).lower()
        eventually(saved, "The requested file did not contain the memo", timeout=65)

    def test_read_incoming_sms(self):
        self.phone.adb("shell", "pm", "grant", "com.digieye", "android.permission.READ_SMS")
        self.phone.adb("emu", "sms", "send", "2025550127", "The picnic is at Willow Park.")
        trace = Path(os.environ["DIGIEYE_TEST_EVENT_LOG"])
        offset = trace.stat().st_size
        def finished_reading():
            with trace.open() as data:
                data.seek(offset)
                reply = "".join(event["data"] for event in map(json.loads, data) if event["type"] == "session.output_transcript.delta")
                return "willow park" in reply.lower()
        self.start_voice()
        with listen(self.phone) as audio:
            self.follow_up("Read my newest text message out loud.")
            eventually(finished_reading, "The assistant did not read the message body", timeout=40)
            time.sleep(1)
        self.assert_spoken(audio, "willow park")

    def test_answer_incoming_call(self):
        self.answer_fixture_call()

    def test_announce_known_caller(self):
        phone = self.phone
        phone.adb("shell","pm","grant","com.digieye","android.permission.READ_CALL_LOG")
        raw_uri = "content://com.android.contacts/raw_contacts"
        def raw_ids():
            return set(re.findall(r"_id=(\d+)",phone.adb("shell","content","query","--uri",raw_uri,"--projection","_id")))
        before = raw_ids()
        phone.adb("shell","content","insert","--uri",raw_uri,"--bind","account_type:n:","--bind","account_name:n:")
        new_ids = raw_ids() - before
        self.assertEqual(len(new_ids),1)
        raw_id = new_ids.pop()
        self.addCleanup(phone.adb,"shell","content","delete","--uri",raw_uri+"/"+raw_id)
        for kind, value in [("name","Robin"),("phone_v2","2025550126")]:
            phone.adb("shell","content","insert","--uri","content://com.android.contacts/data",
                      "--bind","raw_contact_id:i:"+raw_id,"--bind","mimetype:s:vnd.android.cursor.item/"+kind,
                      "--bind","data1:s:"+value)
        # The caller-name row can be partially clipped behind the fixed navigation bar.
        # Scroll it into the middle of the setup page, then verify the actual opt-in.
        phone.adb("shell","input","swipe","540","1700","540","1050","350")
        phone.control("Speak caller names with Digi’s voice",True)
        eventually(lambda: 'name="callerVoiceNames" value="true"' in phone.adb(
            "shell","run-as","com.digieye","cat","shared_prefs/live_workspace.xml"),
            "The fixture did not enable caller-name announcements")
        phone.adb("shell","input","swipe","540","650","540","1800","300")
        self.answer_fixture_call("robin")

    def answer_fixture_call(self, expected_name=None):
        phone = self.phone
        for permission in ("READ_PHONE_STATE", "ANSWER_PHONE_CALLS"):
            phone.adb("shell", "pm", "grant", "com.digieye", "android.permission." + permission)
        phone.adb("shell","settings","put","secure","enabled_accessibility_services",
                  "com.digieye/com.digieye.accessibility.DigiEyeAccessibilityService")
        locked = self.arm_and_lock()
        number = "2025550126"
        def call_state():
            return phone.adb("shell", "dumpsys", "telephony.registry").split("local logs:")[0]
        def hang_up():
            phone.adb("shell", "input", "keyevent", "KEYCODE_ENDCALL")
            eventually(lambda: "mCallState=0" in call_state() and "mCallState=1" not in call_state() and
                       "mCallState=2" not in call_state(), "Fixture failed to hang up",timeout=12)
        self.addCleanup(hang_up)
        with listen(phone) as audio:
            phone.adb("emu", "gsm", "call", number)
            eventually(lambda: "mCallState=1" in call_state(), "Android Telecom never reported ringing")
            # Wait for audible speech and the answer recognizer. Cloud-rendered caller names
            # take variable time, and Android disables this recognizer during the readback.
            eventually(lambda: len(audio)>96000 and max(map(abs,array.array("h",audio[-24000:])),default=0)>300,
                       "No incoming call audio",timeout=12)
            time.sleep(1)
            eventually(lambda:any("source client=VOICE_RECOGNITION" in line and "pack:com.digieye" in line and "silenced:false" in line
                                  for line in phone.adb("shell","dumpsys","audio").splitlines()),
                       "Answer microphone did not open after the announcement",timeout=20)
        announcement = spoken_text(audio)
        self.assertIn("incoming call", announcement)
        if expected_name: self.assertIn(expected_name, announcement)
        self.say("Answer phone.", sample_rate=16000)
        eventually(lambda: "mCallState=2" in call_state(), "The incoming call was not answered")
        eventually(self.telecom_on_speaker,"The answered call stayed on the earpiece",timeout=12)
        time.sleep(2)
        self.assertTrue(self.telecom_on_speaker(),"Speaker routing did not persist after the call connected")
        self.assertTrue(locked())

    def test_locked_wake_lookup_and_rearm(self):
        locked = self.arm_and_lock()
        phone = self.phone
        trace=Path(os.environ["DIGIEYE_TEST_EVENT_LOG"])
        def events(): return [json.loads(line) for line in trace.read_text().splitlines()]
        history = Path(os.environ["DIGIEYE_TEST_TOKEN_FILE"]).parent / ".env-companion/history.json"
        def ready_conversations():
            if not history.exists(): return set()
            return {s["id"] for s in json.loads(history.read_text())["sessions"]
                    if any(line["role"] in ("Phone","DigiEye") and "help" in line["text"].lower() for line in s["lines"])}
        before = ready_conversations()
        self.say("Hey Digi.",sample_rate=16000)
        eventually(lambda:len(ready_conversations() - before) == 1,"Locked wake never reached Listening",timeout=35)
        first = ready_conversations()
        active_session = max(e["session"] for e in events() if e["type"] == "session.opened")
        time.sleep(1)
        self.say("Check the latest news today for me.")
        eventually(lambda:bool(self.provider_events("/v1/responses")),"Did not take the API path",timeout=35)
        interruption_start = time.time_ns() // 1_000_000
        self.say("Can you still hear me while you look that up?")
        def spoken(): return "".join(e["data"] for e in events() if e["type"]=="session.output_transcript.delta").lower()
        eventually(lambda:"museum" in spoken(),"Did not return the news while locked",timeout=50)
        result_ready = self.provider_events("/fixture/web-search-ready")[0]["at"]
        overlap = [e for e in events() if e["session"] == active_session and interruption_start <= e["at"] < result_ready]
        caller = [e for e in overlap if e["type"] == "session.input_transcript.delta"]
        self.assertTrue(caller, "DigiEye did not hear the interruption while the lookup was pending")
        reply = "".join(e["data"] for e in overlap if e["type"] == "session.output_transcript.delta"
                        and e["at"] >= caller[0]["at"])
        self.assertTrue(reply.strip(), "DigiEye waited for the search result before answering the interruption")
        self.assertTrue(locked())
        calls=[e["data"]["name"] for e in events() if e["type"]=="tool.call" and e["session"]==active_session]
        self.assertNotIn("screen",calls)
        self.assertNotIn("apps",calls)
        with listen(phone) as farewell:
            self.follow_up("All right, thanks. Bye, Digi.")
            eventually(lambda:any("source client=VOICE_RECOGNITION" in line and "pack:com.digieye" in line and "silenced:false" in line
                              for line in phone.adb("shell","dumpsys","audio").splitlines()),"Wake mic did not re-arm after farewell")
            time.sleep(.8)
        self.assertTrue(has_farewell_chime(farewell), "The farewell did not produce the descending two-note chime on the speaker")
        self.say("Hi Digi.",sample_rate=16000)
        eventually(lambda:len(ready_conversations() - first) == 1,"Hi Digi did not reach Listening again while locked",timeout=35)
        self.assertTrue(locked())

    def test_hey_digi_from_home_and_across_settings(self):
        self.phone.adb("shell", "pm", "grant", "com.digieye", "android.permission.POST_NOTIFICATIONS")
        self.phone.adb("shell", "settings", "put", "secure", "enabled_accessibility_services",
                       "com.digieye/com.digieye.accessibility.DigiEyeAccessibilityService")
        self.phone.control("Enable Hey Digi across apps", True)
        self.phone.control("Turn off hands-free", timeout=45)
        self.phone.adb("shell", "input", "keyevent", "KEYCODE_HOME")
        trace = Path(os.environ["DIGIEYE_TEST_EVENT_LOG"])
        def sessions():
            return [e["session"] for e in map(json.loads, trace.read_text().splitlines()) if e["type"] == "session.opened"]
        before = sessions()
        self.say("The weather looks lovely today.", sample_rate=16000)
        time.sleep(1)
        self.assertEqual(before, sessions(), "Unrelated speech opened a live session")
        with listen(self.phone) as audio:
            self.say("Hey Digi.", sample_rate=16000)
            eventually(lambda: len(sessions()) > len(before), "Wake did not start a live session", timeout=20)
            time.sleep(8)
        # The short ready cue follows a separate connecting announcement. Save the
        # full mix and grade the last audible utterance without supplying its text.
        keep_audio("wake-speaker", audio, 24000)
        self.say("Open the Android Settings app.")
        eventually(lambda: bool(re.search(r"mCurrentFocus=.*com\.android\.settings/", self.phone.adb("shell", "dumpsys", "window"))),
                   "Settings did not open")
        self.follow_up("On this screen, find Apps and open it for me.")
        # A uiautomator dump temporarily replaces accessibility services. Let the
        # agent inspect and act before attaching the independent screen observer.
        session = sessions()[-1]
        def activated():
            return any(e["type"] == "tool.call" and e["data"]["name"] == "screen" and
                       json.loads(e["data"]["args"]).get("action") == "activate"
                       for e in map(json.loads, trace.read_text().splitlines()) if e["session"] == session)
        eventually(activated, "DigiEye did not try an accessible control", timeout=35)
        time.sleep(2)
        eventually(lambda: any("all" in x.lower() and "apps" in x.lower() for x in self.phone.ui()),
                   "The Apps page never opened", timeout=45)
        self.assertEqual(len(sessions()), len(before) + 1, "The conversation restarted across apps")
        self.follow_up("End the voice session.")
        def wake_mic():
            return any("source client=VOICE_RECOGNITION" in line and "pack:com.digieye" in line and "silenced:false" in line
                       for line in self.phone.adb("shell", "dumpsys", "audio").splitlines())
        eventually(wake_mic, "DigiEye did not return the microphone to wake detection")
        self.say("Hey Digi.", sample_rate=16000)
        eventually(lambda: len(sessions()) == len(before) + 2, "A second wake in Settings did not start a conversation")
        time.sleep(3)
        self.follow_up("Turn off hands-free.")
        eventually(lambda: "HandsFreeService" not in self.phone.adb("shell", "dumpsys", "activity", "services", "com.digieye"),
                   "The spoken off command left hands-free running")
        self.phone.adb("shell", "am", "start", "-n", "com.digieye/.MainActivity")
        self.phone.control("Phone setup")
        self.phone.control("Enable Hey Digi across apps")
        self.assertIn("help", spoken_text(spoken_section(audio, last=True)))

    def test_voice_pauses_when_app_leaves_foreground(self):
        self.start_voice()
        before = self.book()
        self.phone.adb("shell", "input", "keyevent", "KEYCODE_HOME")
        time.sleep(1)
        self.phone.adb("shell", "am", "start", "-n", "com.digieye/.MainActivity")
        self.phone.control("Talk to DigiEye")
        self.assertEqual(before, self.book())

    def test_microphone_permission_denial_and_recovery(self):
        permission = "android.permission.RECORD_AUDIO"
        self.addCleanup(self.phone.adb, "shell", "pm", "grant", "com.digieye", permission)
        self.phone.adb("shell", "pm", "revoke", "com.digieye", permission)
        self.phone.adb("shell", "pm", "clear-permission-flags", "com.digieye", permission, "user-set", "user-fixed")
        self.phone.adb("shell", "am", "start", "-n", "com.digieye/.MainActivity")
        self.phone.control("Conversation", True)
        self.phone.control("Talk to DigiEye", True)
        eventually(lambda: any("record audio" in label.lower() for label in self.phone.ui()),
                   "Expected the microphone-specific Android permission prompt")
        self.phone.control("com.android.permissioncontroller:id/permission_deny_button", True)
        self.phone.control("Microphone permission is needed to talk.")
        self.phone.adb("shell", "pm", "grant", "com.digieye", permission)
        self.start_voice()

    def test_unreachable_backend_preserves_note_and_can_reconnect(self):
        self.start_voice()
        self.say("Create a note titled Shopping. Write these exact words. Fresh bread.")
        eventually(lambda: [words(p) for p in self.current_note()["paragraphs"]] == ["fresh bread"],
                   "A saved draft is required before disconnecting the backend")
        self.phone.control("End voice session", True)
        self.phone.control("Microphone off")
        before = self.book()
        self.phone.adb("reverse", "--remove", "tcp:8787")
        try:
            self.phone.control("Talk to DigiEye", True)
            self.phone.control("Could not connect. Check that your phone is on home Wi-Fi and the DigiEye server on your Mac is awake.", timeout=40)
            self.assertEqual(before, self.book())
        finally:
            self.phone.adb("reverse", "tcp:8787", f"tcp:{BACKEND_PORT}")
        self.start_voice()
        self.assertEqual(before, self.book())
        self.phone.control("End voice session", True)
        self.phone.control("Microphone off")

    def test_silent_recording_does_not_invent_a_note(self):
        before = self.book()
        self.phone.control("Record a memo", True)
        self.phone.control("Stop and save recording")
        time.sleep(1)
        self.phone.control("Stop and save recording", True)
        self.phone.control("Request cloud transcription", True)
        self.phone.control("CONFIRM", True)
        eventually(lambda: any("No audible signal" in label for label in self.phone.ui()),
                   "DigiEye did not explain that the recording was silent")
        self.assertEqual(before, self.book())

    def test_record_cancel_then_transcribe(self):
        before = self.book()
        self.phone.control("Record a memo", True)
        self.phone.control("Stop and save recording")
        self.say("The purple umbrella is in the kitchen.", voice="Daniel", rate=145, noise_db=18)
        self.phone.control("Stop and save recording", True)
        self.phone.control("Recording saved on this phone.")
        directory = "files/voice-memos"
        filename = self.phone.adb("exec-out", "run-as", "com.digieye", "ls", directory).strip()
        self.assertRegex(filename, r"^memo-[0-9]+\.m4a$")
        destination = Path(os.environ["DIGIEYE_TEST_AUDIO_DIR"]) / self._testMethodName
        destination.mkdir(parents=True, exist_ok=True)
        (destination / "device-recording.m4a").write_bytes(self.phone.adb_bytes(
            "exec-out", "run-as", "com.digieye", "cat", directory + "/" + filename))
        self.phone.control("Request cloud transcription", True)
        self.phone.control("CANCEL", True)
        self.assertEqual(before, self.book())
        self.phone.control("Request cloud transcription", True)
        self.phone.control("CONFIRM", True)
        try:
            eventually(lambda: len(self.book().get("notes", [])) == len(before.get("notes", [])) + 1,
                       "Transcription did not save exactly one note")
        except AssertionError as failure:
            labels = [key for key in self.phone.ui() if ":id/" not in key]
            self.fail(str(failure) + ". Android reported: " + repr(labels)[:500])
        self.assertIn("purple umbrella is in the kitchen", words(" ".join(self.current_note()["paragraphs"])))

    def test_transcribe_previous_recording_by_voice(self):
        # Isolate transcription of an existing memo from emulator microphone routing.
        # Android creates and selects the memo normally. Seed only its acoustic contents.
        self.phone.control("Record a memo", True)
        self.phone.control("Stop and save recording")
        time.sleep(1)
        self.phone.control("Stop and save recording", True)
        self.phone.control("Recording saved on this phone.")
        directory = "files/voice-memos"
        name = self.phone.adb("exec-out", "run-as", "com.digieye", "ls", directory).strip()
        self.assertRegex(name, r"^memo-[0-9]+\.m4a$")
        with tempfile.TemporaryDirectory() as folder:
            source, encoded = [str(Path(folder) / file) for file in ("fixture.aiff", "fixture.m4a")]
            subprocess.run(["say", "-v", "Daniel", "-o", source, "The copper kettle is on the shelf."], check=True)
            subprocess.run(["afconvert", "-f", "m4af", "-d", "aac", source, encoded], check=True)
            remote = "/data/local/tmp/digieye-previous-memo.m4a"
            self.phone.adb("push", encoded, remote)
            self.phone.adb("shell", "run-as", "com.digieye", "cp", remote, directory + "/" + name)
        before = self.book()
        self.start_voice()
        self.say("Request cloud transcription of my most recently saved voice memo into a note on my phone.")
        self.phone.control("Transcribe recording?")
        self.phone.control("Allow once")
        self.assertEqual(before, self.book())
        self.follow_up("Yes, go ahead.")
        eventually(lambda: len(self.book().get("notes", [])) == len(before.get("notes", [])) + 1,
                   "The approved recording did not create one local note")
        self.assertIn("copper kettle is on the shelf", words(" ".join(self.current_note()["paragraphs"])))


class EvidenceResult(unittest.TextTestResult):
    def __init__(self, *args):
        super().__init__(*args)
        self.cases = {}

    def startTest(self, test):
        os.environ["DIGIEYE_TEST_CASE"] = test._testMethodName
        self.start = time.monotonic()
        super().startTest(test)

    def stopTest(self, test):
        failed = next((trace for case, trace in self.failures + self.errors if case.id() == test.id()), None)
        self.cases[test.id().split(".")[-1]] = {
            "passed": failed is None, "elapsed_seconds": round(time.monotonic() - self.start, 1),
            "clarifications": getattr(test, "clarifications", 0),
            **({"failure": failed.strip().splitlines()[-1]} if failed else {}),
        }
        if failed:
            self.stream.writeln("  " + failed.strip().splitlines()[-1])
        super().stopTest(test)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--serial", required=True)
    parser.add_argument("--report", type=Path)
    args, cases = parser.parse_known_args()
    os.environ["DIGIEYE_TEST_SERIAL"] = args.serial
    started = time.time()
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    modified = bool(subprocess.check_output(["git", "status", "--porcelain"], cwd=ROOT))
    runner = unittest.TextTestRunner(verbosity=2, resultclass=EvidenceResult)
    result = unittest.main(argv=["journeys", *cases], testRunner=runner, exit=False).result
    if args.report:
        args.report.write_text(json.dumps({
            "commit": revision,
            "started_unix": started, "elapsed_seconds": round(time.time() - started, 1),
            "run": result.testsRun, "passed": result.wasSuccessful(), "cases": result.cases,
            "worktree_modified": modified,
            "failures": {case.id(): error for case, error in result.errors + result.failures},
        }, indent=2) + "\n")
    raise SystemExit(0 if result.wasSuccessful() and result.testsRun else 1)
