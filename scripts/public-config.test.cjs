const { test } = require("node:test");
const assert = require("node:assert/strict");
const { execFileSync } = require("node:child_process");
const path = require("node:path");

test("Expo's public mobile configuration excludes provider credentials", () => {
  const root = path.resolve(__dirname, "..");
  const marker = "DIGIEYE_TEST_PROVIDER_CREDENTIAL";
  const output = execFileSync(process.execPath, [
    "node_modules/expo/bin/cli", "config", "--type", "public", "--json",
  ], {
    cwd: root,
    encoding: "utf8",
    env: {
      ...process.env,
      EXPO_OFFLINE: "1",
      EXPO_NO_TELEMETRY: "1",
      EXPO_NO_DOTENV: "1",
      OPENAI_API_KEY: marker,
      CLAUDE_API_KEY: marker,
    },
  });
  assert.equal(JSON.parse(output).android.package, "com.digieye");
  assert.equal(output.includes(marker), false, "Provider credential present in mobile config");
});
