// A direct request to remember a fact gets a local receipt even if Live acknowledges it in speech.
export function explicitMemory(text: string) {
  const match = /^(?:(?:hey digi|digi|okay|please)[, ]+)*(?:remember|make a mental note)(?: for (?:next time|future conversations))? (?:that )?(.+)$/i.exec(text.trim());
  if (!match || /\?\s*$/.test(text)) return;
  const detail=match[1].replace(/[.!]+$/,"").trim();
  if (detail.length<4 || detail.length>1200 || /^(?:to |when |if |what |how |for future|for next time|the time |me$)/i.test(detail)) return;
  // Let the conversational agent handle ambiguous references and multi-step requests.
  if (/\b(?:password|passcode|pin code|security code|recovery phrase|api key|verification code)\b/i.test(detail)) return;
  const subject=/^my (.{1,75}?) (?:is|are)\b/i.exec(detail)?.[1];
  let topic="notes";
  if (/\bproject\b/i.test(subject ?? "")) topic="projects";
  else if (/\bprefer|favorite|favourite/i.test(detail)) topic="preferences";
  else if (subject) topic="profile";
  let hash=2166136261;
  for (const char of detail.toLowerCase()) hash=Math.imul(hash ^ char.charCodeAt(0),16777619);
  const label=subject?.toLowerCase() ?? (detail.split(/\s+/).slice(0,5).join(" ").slice(0,75)+" "+(hash>>>0).toString(36));
  return {action:"save",topic,label,detail};
}
