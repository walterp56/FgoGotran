"""Offline analytics tests. Record declared test names only, never raw tool output."""
from __future__ import annotations

import os
import re
import shutil

from android_qa import Blocked, command

SUITES = {"app-events": "handler.test.mjs", "analytics-report": "report.test.mjs"}
FIXTURE = "app/src/test/resources/qa/analytics-v2.json"


def required(mode, area):
    return mode in ("full", "release") or area == "analytics"


def node_result(root, suite):
    directory = root / "AWS/Lambda" / ("fgogotran-" + suite) / "test"
    if not (directory / SUITES[suite]).is_file() or not (root / FIXTURE).is_file():
        raise Blocked(f"Missing {SUITES[suite]} or {FIXTURE}")
    node = shutil.which("node")
    if not node:
        raise Blocked("Local Node.js required for analytics QA")
    # No inherited NODE_OPTIONS, credentials, proxy or developer profile paths.
    env = {k: v for k, v in os.environ.items() if k.upper() in ("SYSTEMROOT", "TMP", "TEMP", "TMPDIR")}
    env.update(AWS_EC2_METADATA_DISABLED="true", FGO_HOST_QA="1")
    tests = []
    status = "PASS"
    for path in sorted(directory.glob("*.test.mjs")):
        # Project convention: unique literal titles at top level. Child tests
        # are covered by the TAP totals and their parent's status.
        source = path.read_text(encoding="utf-8-sig")
        names = re.findall(r"""(?m)^test\(\s*(["'])(.+?)\1\s*,""", source)
        names = [name for _, name in names]
        if not names or len(names) != len(set(names)) or len(names) != len(re.findall(r"(?m)^test\b", source)):
            raise Blocked(f"Review top-level test declarations in {path.name}")
        rc, tap = command([node, "--test", "--test-reporter=tap", str(path)], cwd=root, env=env)
        ok = re.findall(r"(?m)^ok \d+ - (.+)$", tap)
        failed = re.findall(r"(?m)^not ok \d+ - (.+)$", tap)
        for name in names:
            tests.append(dict(id=path.name + "#" + name,
                              status="FAIL" if name in failed else "PASS" if name in ok else "NOT RUN"))
        totals = re.findall(r"(?m)^# (tests|pass|fail|cancelled|skipped|todo) (\d+)$", tap)
        counts = {key: int(value) for key, value in totals}
        if rc or failed or counts.get("fail"):
            status = "FAIL"
        elif status != "FAIL" and (sorted(ok) != sorted(names) or len(totals) != 6 or len(counts) != 6
                                   or counts["tests"] < len(names) or counts["pass"] != counts["tests"]
                                   or counts["cancelled"] or counts["skipped"] or counts["todo"]):
            status = "BLOCKED"
    passed = sum(t["status"] == "PASS" for t in tests)
    return dict(status=status, tests=tests, detail=f"Node TAP · {passed}/{len(tests)} top-level tests · {suite}")
