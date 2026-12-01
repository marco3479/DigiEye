"""Run the complete voice suite three times, keeping each fresh AVD's verdicts."""
import ast
import json
import subprocess
import sys
import time
from datetime import datetime, timezone
from pathlib import Path


def main():
    root = Path(__file__).resolve().parents[2]
    cache = root / ".voice-test-cache"
    cache.mkdir(exist_ok=True)
    batch = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    suite = next(node for node in ast.parse((root / "scripts/voice/journeys.py").read_text()).body
                 if isinstance(node, ast.ClassDef) and node.name == "VoiceJourneys")
    cases = sorted(node.name for node in suite.body if isinstance(node, ast.FunctionDef) and node.name.startswith("test_"))
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()
    summary = {"commit": revision, "expected_cases": cases, "runs": []}
    destination = cache / ("reliability-" + batch + ".json")
    for index in range(1, 4):
        print(f"Full voice run {index}/3 ({len(cases)} cases)", flush=True)
        preflight = subprocess.run(["node", "--env-file=server/.env.local", "server/check-live.mjs"], cwd=root)
        if preflight.returncode:
            summary["blocked_before_round"] = index
            summary["reason"] = "quota_exhausted" if preflight.returncode == 2 else "live_session_unavailable"
            summary["passed"] = False
            destination.write_text(json.dumps(summary, indent=2) + "\n")
            print(destination, flush=True)
            return 1
        log = cache / f"reliability-{batch}-{index}.log"
        previous = set(cache.glob("run-*.json"))
        wall_start = time.time()
        awake_start = time.monotonic()
        with log.open("w") as output:
            result = subprocess.run(["caffeinate", "-i", "bash", "scripts/voice/run.sh"],
                                    cwd=root, stdout=output, stderr=subprocess.STDOUT)
        # On macOS the monotonic clock pauses during system sleep. Closing the
        # lid can override an idle-sleep assertion and expire live sessions.
        suspended = round(max(0, time.time() - wall_start - (time.monotonic() - awake_start)), 1)
        fresh = sorted(set(cache.glob("run-*.json")) - previous)
        run = {"log": log.name, "exit_code": result.returncode, "suspended_seconds": suspended, "passed": False}
        if len(fresh) == 1:
            report = json.loads(fresh[0].read_text())
            complete = sorted(report["cases"]) == cases and report["run"] == len(cases)
            stable = report["commit"] == revision and not report["worktree_modified"]
            run.update(report=fresh[0].name, complete=complete, same_clean_revision=stable,
                       cases_passed=sum(case["passed"] for case in report["cases"].values()),
                       failures=[name for name, case in report["cases"].items() if not case["passed"]],
                       passed=complete and stable and suspended < 5 and result.returncode == 0 and report["passed"])
        summary["runs"].append(run)
        summary["passed"] = len(summary["runs"]) == 3 and all(r["passed"] for r in summary["runs"])
        destination.write_text(json.dumps(summary, indent=2) + "\n")
        print(json.dumps(run), flush=True)
    print(destination, flush=True)
    return 0 if summary["passed"] else 1


if __name__ == "__main__":
    sys.exit(main())
