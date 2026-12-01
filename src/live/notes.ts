type Note = { title: string; paragraphs: string[] };
type Book = { notes?: Note[]; selected?: number; previous?: Note };
export type NoteCommand = { action: string; title?: string; text?: string; paragraph?: number; original?: string };
export function editNote(book: Book, command: NoteCommand): string {
  const notes = book.notes ??= [];
  const title = command.title?.trim();
  const index = notes.findIndex(note => note.title.toLowerCase() === title?.toLowerCase());
  if (command.action === "list") return notes.map(note => note.title).join(", ") || "No saved notes.";
  if (command.action === "create") {
    if (!title || index >= 0) return "Choose a unique note title.";
    notes.push({ title, paragraphs: command.text ? [command.text] : [] });
    book.selected = notes.length - 1;
    delete book.previous;
    return "Saved " + title + ".";
  }
  if (command.action === "open") {
    if (index < 0) return "That title was not found.";
    book.selected = index;
    delete book.previous;
  }
  if (title && command.action !== "rename") {
    if (index < 0) return "That title was not found.";
    if (command.action !== "read" && index !== book.selected) return "Open " + notes[index].title + " before editing it.";
  }
  const note = notes[command.action === "read" && title ? index : book.selected ?? -1];
  if (!note) return "Create or open a note first.";
  const number = command.paragraph ?? note.paragraphs.length;
  const selected = note.paragraphs[number - 1];
  if (command.action === "open" || command.action === "read") {
    if (!note.paragraphs.length) return note.title + " is empty.";
    return selected === undefined ? "That paragraph does not exist." : note.title + ", paragraph " + number + ". " + selected;
  }
  if (command.action === "undo") {
    if (!book.previous) return "There is no previous edit to undo.";
    notes[book.selected!] = book.previous;
    delete book.previous;
    return "Edit undone.";
  }
  const previous = { title: note.title, paragraphs: [...note.paragraphs] };
  switch (command.action) {
    case "append":
      if (!command.text?.trim()) return "Dictate the paragraph.";
      note.paragraphs.push(command.text);
      break;
    case "replace_text": {
      const original = command.original;
      if (!original || !selected || !command.text?.trim()) return "Specify the paragraph, original words and replacement.";
      const first = selected.indexOf(original);
      if (first < 0 || first !== selected.lastIndexOf(original)) return "The original words must occur exactly once in that paragraph.";
      note.paragraphs[number - 1] = selected.slice(0, first) + command.text + selected.slice(first + original.length);
      break;
    }
    case "replace":
      if (!command.paragraph || !selected || !command.text?.trim()) return "Specify an existing paragraph and replacement text.";
      note.paragraphs[number - 1] = command.text;
      break;
    case "rename":
      if (!title || (index >= 0 && index !== book.selected)) return "Choose a unique title.";
      note.title = title;
      break;
    default: return "Unknown note command.";
  }
  book.previous = previous;
  return "Saved " + note.title + ". " + (command.text ?? "");
}

export function storeTranscript(book: Book, text: string, date = new Date()): string {
  const base = "Recording " + date.toISOString();
  let title = base;
  let suffix = 1;
  while (book.notes?.some(note => note.title === title)) title = base + " " + ++suffix;
  return editNote(book, { action: "create", title, text });
}
