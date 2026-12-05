#!/usr/bin/env python3
"""CI check for the managed-config sandbox repositories (slice B5). Python 3 standard library only.

    managed-config-ci.py <repo-dir> <rules.json>

Validates every *.yaml file under <repo-dir> (the pull request's branch is checked out there):
  schema   the required top-level keys are present; `spec` is a flat mapping of dotted field path -> scalar
  bounds   a numeric field whose path matches a rule's pattern lies within [min, max]; a matching field must be numeric
  secrets  no field NAME and no field VALUE looks like a credential
Prints one JSON document {"passed": bool, "checks": [...], "violations": [...]} and exits 0 (passed) or 1 (failed).
The rules come from config/gitops.yaml (the platform converts them to JSON); nothing is decided here.
"""
import fnmatch
import json
import os
import re
import sys

NUM = re.compile(r"^-?(0|[1-9][0-9]*)(\.[0-9]+)?$")


SPEC_LINE = re.compile(r'^\s+("(?:[^"\\]|\\.)*"):\s*(.*)$')


def parse(text):
    """The files the platform writes: top-level `key: scalar` lines and one `spec:` block of `  "dotted.path": scalar`.
    Returns (top-level keys incl. `spec` if present, spec mapping)."""
    top, spec, in_spec = {}, {}, False
    for raw in text.splitlines():
        if not raw.strip() or raw.lstrip().startswith("#"):
            continue
        if raw[0] not in " \t":
            key, _, val = raw.partition(":")
            key = key.strip()
            in_spec = key == "spec" and not val.strip()
            top[key] = {} if in_spec else scalar(val)
            continue
        m = SPEC_LINE.match(raw) if in_spec else None
        if not m:
            raise ValueError("not a `\"field\": value` line of the spec block: " + raw.strip())
        spec[json.loads(m.group(1))] = scalar(m.group(2))
    return top, spec


def scalar(v):
    v = v.strip()
    if v == "" or v in ("null", "~"):
        return None
    if v.startswith('"'):
        return json.loads(v)
    if v in ("true", "false"):
        return v == "true"
    if NUM.match(v):
        return float(v) if "." in v else int(v)
    return v


def main():
    root, rules_path = sys.argv[1], sys.argv[2]
    rules = json.load(open(rules_path))
    required = rules.get("required_keys", [])
    bounds = rules.get("bounds", [])
    key_pats = [re.compile(p) for p in rules.get("secrets", {}).get("key_patterns", [])]
    val_pats = [re.compile(p) for p in rules.get("secrets", {}).get("value_patterns", [])]
    checks, violations, files = [], [], []
    for dirpath, dirs, names in os.walk(root):
        dirs[:] = [d for d in dirs if d not in (".git", "deployed")]
        for n in sorted(names):
            if n.endswith((".yaml", ".yml")):
                files.append(os.path.join(dirpath, n))
    if not files:
        violations.append({"check": "schema", "file": ".", "message": "no configuration files found"})
    for path in sorted(files):
        rel = os.path.relpath(path, root)
        try:
            top, spec = parse(open(path, encoding="utf-8").read())
        except Exception as e:  # noqa: BLE001 - any parse problem is a CI failure with its message
            violations.append({"check": "schema", "file": rel, "message": "cannot parse: %s" % e})
            continue
        for k in required:
            if k not in top or top[k] in (None, ""):
                violations.append({"check": "schema", "file": rel, "message": "missing required key `%s`" % k})
        for field, value in spec.items():
            for rule in bounds:
                if fnmatch.fnmatchcase(field, rule["field"]):
                    if isinstance(value, bool) or not isinstance(value, (int, float)):
                        violations.append({"check": "bounds", "file": rel, "field": field,
                                           "message": "must be numeric, got %r" % (value,)})
                    else:
                        lo, hi = rule.get("min"), rule.get("max")
                        if (lo is not None and value < lo) or (hi is not None and value > hi):
                            violations.append({"check": "bounds", "file": rel, "field": field, "value": value,
                                               "message": "%s = %s is outside [%s, %s]" % (field, value, lo, hi)})
            for p in key_pats:
                if p.search(field):
                    violations.append({"check": "secrets", "file": rel, "field": field,
                                       "message": "field name looks like a credential"})
                    break
            if isinstance(value, str):
                for p in val_pats:
                    if p.search(value):
                        violations.append({"check": "secrets", "file": rel, "field": field,
                                           "message": "value looks like a secret (value not echoed)"})
                        break
    for name in ("schema", "bounds", "secrets"):
        bad = [v for v in violations if v["check"] == name]
        checks.append({"name": name, "passed": not bad, "violations": len(bad)})
    out = {"passed": not violations, "files_checked": len(files), "checks": checks, "violations": violations}
    print(json.dumps(out))
    return 0 if not violations else 1


if __name__ == "__main__":
    sys.exit(main())
