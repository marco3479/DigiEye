import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import ts from "typescript";
async function load(name) {
  const source = readFileSync(new URL("../src/live/" + name + ".ts", import.meta.url), "utf8");
  const js = ts.transpileModule(source, { compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ES2022 } }).outputText;
  return import("data:text/javascript;base64," + Buffer.from(js).toString("base64"));
}
const { editNote, storeTranscript } = await load("notes");
const { ToolCalls } = await load("toolCalls");
const { reviewAnswer, approveGroup } = await load("review");

test("dictate, rename, replace one paragraph, undo and resume after restart", () => {
  const book = {};
  editNote(book, { action: "create", title: "Friday ideas" });
  editNote(book, { action: "rename", title: "Saturday ideas" });
  editNote(book, { action: "append", text: "First thought." });
  editNote(book, { action: "append", text: "Second thought." });
  editNote(book, { action: "replace", paragraph: 1, text: "New first thought." });
  assert.match(editNote(book, { action: "read", paragraph: 1 }), /New first thought/);
  editNote(book, { action: "undo" });
  const reopened = JSON.parse(JSON.stringify(book));
  assert.match(editNote(reopened, { action: "read" }), /Saturday ideas, paragraph 2. Second thought/);
  assert.match(editNote(reopened, { action: "read", paragraph: 1 }), /First thought/);
  editNote(reopened, { action: "replace_text", paragraph: 1, original: "First", text: "Earlier" });
  assert.match(editNote(reopened, { action: "read", paragraph: 1 }), /Earlier thought/);
  editNote(reopened, { action: "append", text: "Today or today or today." });
  assert.match(editNote(reopened, { action: "replace_text", original: "today", text: "tomorrow" }), /exactly once/);
  assert.match(editNote(reopened, { action: "read" }), /Today or today or today/);
  storeTranscript(reopened, "Exactly as spoken.");
  assert.match(editNote(reopened, { action: "read" }), /Exactly as spoken/);
});
test("overlapping delegations, split outputs and replays execute each tool call once", () => {
  const calls = new ToolCalls();
  function collect(id, type, item, output) {
    return calls.collect({ type: "response.event", delegation_id: id, event: { type, item, response: { output } } });
  }
  const call = id => ({ type: "function_call", call_id: id, name: "note", arguments: "{}" });
  collect("one", "response.output_item.done", call("a"));
  collect("two", "response.output_item.done", call("b"));
  assert.deepEqual(collect("two", "response.completed"), [call("b")]);
  assert.deepEqual(collect("one", "response.done", null, [call("a"),call("c")]), [call("a"),call("c")]);
  assert.deepEqual(collect("one", "response.done", null, [call("a")]), []);
});
test("spoken approval accepts complete, unambiguous commands only", () => {
  for (const phrase of ["Confirm action.","Yes, please.","Yes, go ahead.","Sí, dale.","Claro, por favor."]) assert.equal(reviewAnswer(phrase), true);
  assert.equal(reviewAnswer(" Cancel action!"), false);
  for (const words of ["no", "do not confirm action", "change the number"]) assert.equal(reviewAnswer(words), false);
  for (const words of ["yes, but wait","¿Sí?","sí, pero cambia el nombre","confirm action tomorrow",""]) assert.equal(reviewAnswer(words), undefined);
});

test("a one-off yes does not grant repeated changes", () => {
  for (const reply of ["Yes.", "Sí, dale.", "Did you say allow the rest?", "No, do not allow the rest"]) assert.equal(approveGroup(reply), false);
  for (const reply of ["Go ahead with the rest.", "Haz el resto.", "Allow the rest.", "Permite el resto.", "Sí, autoriza estos cambios."]) assert.equal(approveGroup(reply), true);
});

test("reading a named note leaves the selected draft and its undo intact", () => {
  const book = {};
  editNote(book, { action: "create", title: "Trips", text: "Take the train." });
  editNote(book, { action: "create", title: "Shopping", text: "Bread" });
  editNote(book, { action: "append", text: "Milk" });
  const before = structuredClone(book);
  assert.match(editNote(book, { action: "read", title: "trips" }), /Take the train/);
  assert.match(editNote(book, { action: "read", title: "missing" }), /not found/);
  assert.match(editNote(book, { action: "append", title: "Trips", text: "Oops" }), /Open Trips/);
  assert.deepEqual(book, before);
});

test("spoken approvals distinguish a session choice from one action and from a question",()=>{
  for(const reply of ["Just once","Solo una vez","Allow once"]) assert.equal(reviewAnswer(reply),true);
  for(const reply of ["The rest","El resto","Allow file moves for this conversation","Allow the rest of the file moves this conversation","Sí, permite el resto de los movimientos de archivos en esta conversación"]) assert.equal(approveGroup(reply,"file moves"),true);
  assert.equal(approveGroup("Allow file moves for this conversation","contact edits"),false);
  assert.equal(approveGroup("Allow file moves for this conversation?","file moves"),false);
});
