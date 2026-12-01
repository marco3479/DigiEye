// Load the production TypeScript in Node, substituting only the Android/WebRTC boundaries.
const ts = require("typescript");
const { readFileSync } = require("node:fs");
const { resolve } = require("node:path");

module.exports = function load(name, bindings = {}) {
  const path = resolve(__dirname, "../../src/live", name + ".ts");
  const js = ts.transpileModule(readFileSync(path, "utf8"), {
    compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022 },
  }).outputText;
  const result = {};
  const lookup = id => {
    if (Object.hasOwn(bindings, id)) return bindings[id];
    if (id === "../../server/error-details.cjs") return require("../../server/error-details.cjs");
    if (id.startsWith("./")) return load(id.slice(2), bindings);
    throw Error("Unconfigured test boundary: " + id);
  };
  new Function("require", "exports", js)(lookup, result);
  return result;
};
