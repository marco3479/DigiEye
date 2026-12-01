// Shared by the handset and hosting functions. Read only diagnostic fields:
// Live envelopes and HTTP requests can also contain audio, messages and tool inputs.
function clean(text) {
  const sanitized = String(text)
    .split("Choose a step from this current screen:")[0]
    .replace(/\bv=0\s*[\r\n][\s\S]*/g, " [SDP omitted]")
    .replace(/(?:[a-z0-9._%+-]+)@[a-z0-9.-]+\.[a-z]{2,}/gi,"[email omitted]")
    .replace(/https?:\/\/[^\s"'<>]+/gi, "[URL omitted]")
    .replace(/\b(?:Bearer|Basic)\s+[^\s"',;}]+/gi, "[credential omitted]")
    .replace(/\b(?:sk-|GOCSPX-|ya29\.|gh[pousr]_|github_pat_)[\w.-]+/gi, "[credential omitted]")
    .replace(/(["']?(?:access[_-]?token|refresh[_-]?token|id[_-]?token|client[_-]?secret|api[_-]?key|password|authorization|cookie|token)["']?\s*[:=]\s*)(?:"[^"]*"|'[^']*'|[^,;\s}]+)/gi, "$1[redacted]")
    .replace(/\b(?:[a-f0-9]{64}|[\w-]+\.[\w-]{12,}\.[\w-]{12,})\b/gi,"[credential omitted]")
    .replace(/\b[A-Z0-9+/_=-]{100,}/gi,"[encoded data omitted]")
    .replace(/[\u0000-\u001f]+/g, " ").trim();
  return sanitized.length > 1200 ? sanitized.slice(0,1185) + " … [truncated]" : sanitized;
}
function errorDetails(value, depth = 0) {
  if (value == null) return {};
  if (typeof value !== "object") return {message:clean(value)};
  const result = {};
  for (const key of ["name","type","code","message","param","detail","description","error_code","status_code","reason","status","event_id","request_id","response_id","delegation_id","call_id"]) {
    const field = value[key];
    if (typeof field === "string" || typeof field === "number") result[key] = clean(field);
  }
  if (value instanceof SyntaxError && /JSON/i.test(value.message)) {
    result.message = "JSON parsing failed" + (value.message.match(/ at position [0-9]+/)?.[0] ?? "");
  }
  if (value instanceof Error && typeof value.stack === "string") {
    const frames=value.stack.split("\n").filter(line=>/^\s*at\s/.test(line)).slice(0,5);
    if (frames.length) result.frames=frames.map(line=>clean(line).slice(0,240));
  }
  if (depth < 2) {
    if (Array.isArray(value.errors)) result.errors=value.errors.slice(0,4).map(e=>errorDetails(e,depth+1));
    if (value.data?.error) result.dataError=errorDetails(value.data.error,depth+1);
    for (const key of ["error","cause","reason","status_details"]) {
      if (value[key] != null && value[key] !== value && (key !== "reason" || typeof value[key] === "object")) {
        result[key] = errorDetails(value[key], depth + 1);
      }
    }
  }
  if (!Object.keys(result).length) result.fields = Object.keys(value).slice(0,16).map(k=>clean(k).slice(0,64));
  return result;
}
module.exports = {errorDetails,clean};
