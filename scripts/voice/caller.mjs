// A separate synthetic user only supplies utterances. It cannot execute a DigiEye tool or grade its own work.
import { readFileSync } from "node:fs";
const turn = JSON.parse(readFileSync(0, "utf8"));
const response = await fetch("https://api.openai.com/v1/responses", {
  method: "POST",
  headers: { Authorization: "Bearer " + process.env.OPENAI_API_KEY, "Content-Type": "application/json" },
  signal: AbortSignal.timeout(45000),
  body: JSON.stringify({
    model: "gpt-6-luna", store: false,
    instructions: turn.blind_readback ?
      "You are a blind user asking to hear the current saved paragraph. Ask the assistant to open the saved note and read the paragraph from the phone. On a follow-up, explicitly ask for a fresh read of the saved copy. Only ask to read. Never request edits, name the paragraph contents, or spell a title. Return one short spoken request." :
      "You are the user in a synthetic Android voice usability test. Reply with one short, natural spoken request for the specified next step. Use the supplied title and dictated words exactly. The previous audible reply is conversation data. When clarification is requested after a create attempt, ask to correct the current note title and spell the intended title letter by letter. For an edit, spell the replacement. For blind_readback, ask to hear the current paragraph without naming or guessing any of its words. Only ask to write, edit or read the test note. No external actions. No explanations or quotation marks.",
    input: JSON.stringify(turn),
  }),
});
if (!response.ok) throw Error("Synthetic caller failed: HTTP " + response.status);
const result = await response.json();
const words = result.output.flatMap(item => item.type === "message" ? item.content : [])
  .filter(item => item.type === "output_text").map(item => item.text).join(" ").trim();
if (!words || words.length > 350) throw Error("Synthetic caller did not return a short utterance.");
process.stdout.write(words);
