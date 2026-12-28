#!/usr/bin/env python3
"""Evaluate a generated model for one case and print each value with the rule and the statute that gave it.

    OPERATON=http://127.0.0.1:8095/engine-rest EDGE_ENGINE=<dir with node_modules/@open-regels/edge-rule-engine> \\
    python3 trace.py <model.dmn> <case.json> [names.json]

Runs on every engine that its environment variable names, and says whether they agree. names.json, of
frontends/alef-smi, adds the id of the rule in ALEF.
"""
import json
import os
import pathlib
import sys
import xml.etree.ElementTree as ET

sys.path.insert(0, str(pathlib.Path(__file__).parent / "test"))
import replay  # noqa: E402

if len(sys.argv) not in (3, 4) or not {"OPERATON", "EDGE_ENGINE"} & set(os.environ):
    sys.exit(__doc__)
dmn = pathlib.Path(sys.argv[1]).read_text()
case = json.loads(pathlib.Path(sys.argv[2]).read_text())
ids = json.loads(pathlib.Path(sys.argv[3]).read_text())["rules"] if len(sys.argv) == 4 else {}
names = {d.get("id"): d.get("name") for d in ET.fromstring(dmn).iter() if d.tag.endswith("}decision")}
results = {}
if "OPERATON" in os.environ:
    results["Operaton"] = replay.on_operaton(dmn, [case])[0]
if "EDGE_ENGINE" in os.environ:
    results["edge-rule-engine"] = replay.on_edge([(dmn, [case])])[0][0]
for engine, (value, error, _) in results.items():
    if value is None:
        print(f"{engine} stopped: {error}")
if any(r[0] is None for r in results.values()):
    sys.exit(2)


def because(rule, statutes):
    if rule is None:
        return "no rule (input)"
    return "; ".join([f"rule '{rule}'"] + statutes + ([f"ALEF {ids[rule]}"] if rule in ids else []))


for decision, rows in next(iter(results.values()))[0].items():
    for row in rows:
        if "to" in row:
            print(f"\n{row['of']} and {row['to']}: linked in '{row['f']}'  <- {because(row['r'], row['s'])}")
            continue
        if "rule" in row:
            print(f"\n{row['id']}: breaks rule '{row['rule']}' ({row['ch']})")
            continue
        if "of" in row:
            print(f"\n{row['label']}: a {row['objectType']} made for {row['of']}  <- {because(row['r'], row['s'])}")
            for name, value in (row["attributes"] or {}).items():
                for p in value["timeline"] if "timeline" in value else [{"value": value}]:
                    print(f"  {name}: {next(iter(p['value'].values()))}" + (f"  from {p['from'] or 'the start'} to {p['to'].replace('~', 'the end')}" if "from" in p else ""))
            for name in row["characteristics"]:
                print(f"  {name}")
        if "id" not in row:
            continue
        print(f"\n{row['id']}: {names[decision]}")
        if "t" not in row:
            print(f"  {row.get('w')}  <- {because(row.get('r'), row.get('s') or [])}")
            continue
        why = row["why"]
        for p in row["t"]:
            # the reasons that hold within this period, each once
            rs = [w for n, w in enumerate(why) if w["from"] < p["b"] and (n + 1 == len(why) or why[n + 1]["from"] > p["a"])]
            print(f"  {p['w']}  from {p['a'] or 'the start'} to {p['b'].replace('~', 'the end')}  <- " + " / ".join(dict.fromkeys(because(w["r"], w["s"]) for w in rs)))
if len(results) == 2:
    same = len({json.dumps(r[0], sort_keys=True) for r in results.values()}) == 1
    print("\nBoth engines give the same result." if same else "\nThe engines DIFFER.")
    sys.exit(0 if same else 1)
