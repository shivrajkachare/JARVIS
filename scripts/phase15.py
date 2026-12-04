"""Run one offline regression and print a source-bound receipt, or inspect the acceptance ledger."""
import argparse
from collections import Counter
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
from datetime import datetime, timezone

ROOT = Path(__file__).resolve().parents[1]
MANIFEST = ROOT / "docs/phase15-manifest.json"
STATES = set("NOT_STARTED IN_PROGRESS FAILED SELF_HEALING RETESTING PASS BLOCKED DEFERRED MANUAL_ACCEPTANCE_REQUIRED".split())
SERVICES = {"AI-TEST": "ai-intelligence", "VOICE-TEST": "voice-processing", "DESK-TEST": "desktop-automation"}
JAVA = {"ID-JAVA": "identity-security", "AS-JAVA": "assistant-conversation", "TASK-JAVA": "task-automation"}
NODE = {"WEB-TEST": ("frontend", "test"), "WEB-TSC": ("frontend", "typecheck"),
        "WEB-LINT": ("frontend", "lint"), "MOB-TEST": ("mobile", "test"), "MOB-TSC": ("mobile", "typecheck")}
OFFLINE = {"OFF-01": "test_foundation_contracts.py", "SEC-CONTRACT": "test_delegation_contracts.py",
           "OBS-PROBE": "test_jarvis_observability.py"}
PS_TESTS = {"DB-RUNNER": "Test-IdentityPostgresAcceptance.ps1", "DB-COMPARE": "Test-RetainedIdentityMetadata.ps1",
            "DB-PROCESS": "Test-IdentityPostgresProcessIdentity.ps1", "ENV-SIM": "test-infrastructure.ps1"}


def source_digest():
    # Include tracked and pending source bytes, including missing tracked paths. Exclude the evidence ledger itself.
    names = subprocess.check_output(["git", "ls-files", "-co", "--exclude-standard", "-z"], cwd=ROOT).split(b"\0")
    digest = hashlib.sha256()
    for raw in sorted(set(filter(None, names))):
        name = raw.decode("utf-8")
        if name in {"docs/phase15-manifest.json", "docs/phase15-acceptance.md"}:
            continue
        path = ROOT / name
        data = hashlib.sha256(path.read_bytes()).hexdigest() if path.is_file() else "absent"
        digest.update(raw + b"\0" + data.encode("ascii") + b"\n")
    return digest.hexdigest()


def recipes(case, env):
    if case in SERVICES:
        cwd = ROOT / "python-services" / SERVICES[case]
        env["PYTEST_DISABLE_PLUGIN_AUTOLOAD"] = "1"
        return cwd, [cwd / ".venv/Scripts/python.exe", "-B", "-m", "pytest", "-q", "-p", "no:cacheprovider"]
    if case in JAVA:
        env["MAVEN_USER_HOME"] = str(Path(os.environ["USERPROFILE"]) / ".m2")
        env["MAVEN_OPTS"] = "-Xms32m -Xmx160m -XX:+UseSerialGC"
        cache = ROOT / "backend/assistant-conversation/target/maven-repository"
        return ROOT, [ROOT / "backend/mvnw.cmd", "-s", "scripts/tests/identity-postgres-maven-settings.xml",
                      "-B", "-ntp", "-o", "-Dmaven.repo.local=" + cache.as_posix(),
                      "-DargLine=-Xms32m -Xmx192m -XX:+UseSerialGC", "-Dsurefire.timeout=90",
                      "-f", "backend/" + JAVA[case] + "/pom.xml", "test"]
    if case in NODE:
        directory, command = NODE[case]
        return ROOT / directory, ["npm.cmd", "run", command]
    if case in OFFLINE:
        return ROOT, [ROOT / "python-services/ai-intelligence/.venv/Scripts/python.exe", "-B",
                      "scripts/tests/" + OFFLINE[case]]
    if case in PS_TESTS:
        return ROOT, ["powershell.exe", "-NoProfile", "-ExecutionPolicy", "RemoteSigned", "-File",
                      "scripts/tests/" + PS_TESTS[case]]
    raise ValueError("Select an offline regression suite. Use the owner procedure for live cases.")


def resource_gate():
    probe = r"""
$ErrorActionPreference='Stop'
Get-Counter '\Memory\Available MBytes','\Memory\% Committed Bytes In Use','\Memory\Pages Input/sec' -SampleInterval 2 -MaxSamples 2 |
ForEach-Object { $s=$_.CounterSamples
    if ($s.Count -ne 3 -or @($s | Where-Object {$_.Status -notin 0,1}).Count) {throw 'Counter unavailable'}
    [ordered]@{availableMiB=$s[0].CookedValue;commitPercent=$s[1].CookedValue;pagesInputPerSec=$s[2].CookedValue} | ConvertTo-Json -Compress
}
"""
    output = subprocess.check_output(["powershell.exe", "-NoProfile", "-Command", probe], text=True, timeout=15)
    samples = [json.loads(line) for line in output.splitlines() if line.strip()]
    if (len(samples) != 2 or any(s["availableMiB"] < 640 or not 0 <= s["commitPercent"] < 85
                                 or s["pagesInputPerSec"] < 0 for s in samples)
            or all(s["pagesInputPerSec"] > 50 for s in samples)):
        raise ValueError("Isolated resource gate deferred this suite: " + json.dumps(samples))
    return samples


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["summary", "list", "digest", "run"])
    parser.add_argument("scenario", nargs="?")
    args = parser.parse_args()
    ledger = json.loads(MANIFEST.read_text(encoding="utf-8"))
    rows = ledger["scenarios"]
    ids = {r["id"] for r in rows}
    if not rows or len(ids) != len(rows) or any(r["status"] not in STATES or not r["criterion"] for r in rows):
        raise ValueError("Invalid scenario ledger")
    if args.action == "digest":
        print(source_digest())
    elif args.action == "list":
        for row in rows:
            print(row["id"], row["status"], row["criterion"])
    elif args.action == "summary":
        print(json.dumps({"unique": len(rows), "statuses": Counter(r["status"] for r in rows)}, sort_keys=True))
    else:
        if args.scenario not in ids:
            parser.error("Select a known scenario ID")
        env = os.environ.copy()
        cwd, command = recipes(args.scenario, env)
        samples = resource_gate()
        fingerprint = source_digest()
        started = datetime.now(timezone.utc).isoformat()
        result = subprocess.run(command, cwd=cwd, env=env)
        stable = source_digest() == fingerprint
        print(json.dumps({"id": args.scenario, "started": started, "finished": datetime.now(timezone.utc).isoformat(),
                          "exitCode": result.returncode, "sourceSha256": fingerprint,
                          "sourceStable": stable, "resources": samples}, sort_keys=True))
        return result.returncode or (0 if stable else 2)
    return 0


if __name__ == "__main__":
    sys.exit(main())
