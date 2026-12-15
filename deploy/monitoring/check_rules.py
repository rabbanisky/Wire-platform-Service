#!/usr/bin/env python3
"""Checks the alert rules and dashboards.   check_rules.py <path to promtool>

1. Every alert says what it means and points at a runbook section that exists.
2. promtool accepts the rules, and the behaviour tests in tests/ pass.
3. Every dashboard in deploy/grafana/ is JSON with its own uid, and promtool can parse every query in it.
"""
import json
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile

import yaml

root = pathlib.Path(__file__).resolve().parents[2]
rules = yaml.safe_load((root / "deploy/monitoring/rules/wire-alerts.yaml").read_text(encoding="utf-8"))
runbook = (root / "docs/RUNBOOKS.md").read_text(encoding="utf-8")
anchors = {re.sub(r"[^a-z0-9 -]", "", h.lower()).replace(" ", "-") for h in re.findall(r"^## (.+?)\s*$", runbook, re.M)}

errors, names = [], []
for group in rules["groups"]:
    for rule in group["rules"]:
        name = rule.get("alert", "?")
        names.append(name)
        if rule.get("labels", {}).get("severity") not in ("critical", "warning"):
            errors.append(f"{name}: severity must be critical or warning")
        notes = rule.get("annotations", {})
        for key in ("summary", "description", "impact", "investigation", "runbook_url"):
            if not notes.get(key):
                errors.append(f"{name}: annotation '{key}' is missing")
        if notes.get("runbook_url", "").partition("#")[2] not in anchors:
            errors.append(f"{name}: runbook section not found in docs/RUNBOOKS.md")
errors += [f"{n}: alert name used twice" for n in sorted(set(names)) if names.count(n) > 1]

if errors:
    sys.exit("\n".join(errors))
print(f"{len(names)} alert rules: annotations and runbook links OK", flush=True)

promtool = sys.argv[1]
monitoring = root / "deploy/monitoring"
subprocess.run([promtool, "check", "rules", str(monitoring / "rules/wire-alerts.yaml")], check=True)

# promtool also compares annotation text in behaviour tests; test a copy without it, so wording can change freely.
for group in rules["groups"]:
    for rule in group["rules"]:
        del rule["annotations"]
with tempfile.TemporaryDirectory() as tmp:
    work = pathlib.Path(tmp)
    (work / "rules").mkdir()
    (work / "tests").mkdir()
    (work / "rules/wire-alerts.yaml").write_text(yaml.safe_dump(rules), encoding="utf-8")
    shutil.copy(monitoring / "tests/wire-alerts.test.yaml", work / "tests")
    subprocess.run([promtool, "test", "rules", "wire-alerts.test.yaml"], cwd=work / "tests", check=True)

# Grafana variables are replaced by sample values, then the queries are checked as if they were recording rules.
uids, queries = [], []
for path in sorted((root / "deploy/grafana").glob("*.json")):
    board = json.loads(path.read_text(encoding="utf-8"))
    uids.append(board["uid"])
    for panel in board["panels"]:
        for target in panel.get("targets", []):
            expr = target.get("expr") or target["promQLQuery"]["expr"]
            queries.append({"record": f"dashboard_query_{len(queries)}",
                            "expr": expr.replace("$service", "user-wire-transaction")})
if len(set(uids)) != len(uids):
    sys.exit("two dashboards share a uid")
with tempfile.TemporaryDirectory() as tmp:
    file = pathlib.Path(tmp) / "dashboards.yaml"
    file.write_text(yaml.safe_dump({"groups": [{"name": "dashboards", "rules": queries}]}), encoding="utf-8")
    subprocess.run([promtool, "check", "rules", str(file)], check=True)
print(f"{len(uids)} dashboards, {len(queries)} queries: OK")
