#!/usr/bin/env python3
"""Spike runner: lower goldens, evaluate their cases on Operaton and on the
edge-rule-engine, and compare with the hand-written expectations.

    EDGE_ENGINE=<dir with node_modules/@open-regels/edge-rule-engine> \\
    OPERATON=http://127.0.0.1:8095/engine-rest python3 run.py [golden ...]

Without arguments: every golden of the corpus. Exits non-zero on any mismatch.
"""
import collections
import json
import os
import pathlib
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import uuid
from fractions import Fraction

from lower import Lowering, Refuse

BASE = os.environ.get("OPERATON", "http://127.0.0.1:8095/engine-rest")
GOLDEN = pathlib.Path(os.environ.get("GOLDEN") or pathlib.Path(__file__).resolve().parents[3] / "corpus" / "golden")
EDGE = """import {pathToFileURL} from 'url';import {createRequire} from 'module';import fs from 'fs';
const e=await import(process.argv[2]);const jobs=JSON.parse(fs.readFileSync(process.argv[3],'utf8'));const out=[];
for(const j of jobs){let m;try{m=e.parseDmn(j.xml)}catch(x){out.push(j.cases.map(()=>({error:'parse: '+x.message})));continue}
out.push(j.cases.map(v=>{const t=performance.now();try{return {value:e.evaluateRest(m,'outcome',v)[0].outcome.value,ms:performance.now()-t}}catch(x){return {error:String(x.message)}}}))}
fs.writeFileSync(process.argv[4],JSON.stringify(out))"""


def post(path, body, ctype="application/json"):
    try:
        with urllib.request.urlopen(urllib.request.Request(BASE + path, body, {"Content-Type": ctype})) as r:
            return json.load(r)
    except urllib.error.HTTPError as e:
        raise RuntimeError(e.read().decode()[:300])


def deploy(xml):
    b = uuid.uuid4().hex
    part = lambda h, v: f"--{b}\r\nContent-Disposition: form-data; {h}\r\n\r\n{v}\r\n"
    body = part('name="deployment-name"', "uchar-spike") + part('name="m"; filename="m.dmn"', xml) + f"--{b}--\r\n"
    d = post("/deployment/create", body.encode(), f"multipart/form-data; boundary={b}")
    return d["id"], next(k for k, v in d["deployedDecisionDefinitions"].items() if v["key"] == "outcome")


def variables(case):
    js = lambda v: {"type": "Json", "value": json.dumps(v)}
    return {"instances": js(case["input"]["instances"]), "parameters": js(case["input"]["parameters"]),
            "asOfDate": {"type": "String", "value": case["asOfDate"]}}


def value(v):
    if v is None:
        return None
    if len(v) > 1:
        raise Refuse("a case value with a unit")
    (k, x), = v.items()
    return Fraction(x) if k == "number" else x


def canonical(segs):
    out = []
    for a, b, w in segs:
        if out and out[-1][1] == a and out[-1][2] == w:
            out[-1] = (out[-1][0], b, w)
        else:
            out.append((a, b, w))
    return out


def compare(case, low, result):
    """the expectations of a case that the result misses"""
    keys, bad = low.result_keys(), []
    rows = {(k, r["id"]): r for i, k in keys.items() if k[0] not in ("fact", "consistency") for r in result[i] or []}
    kind = {i["label"]: i["objectType"] for i in case["input"]["instances"]}
    inputs = {i["label"]: i for i in case["input"]["instances"]}
    facts = set()
    for (k, l), r in rows.items():
        if r.get("f"):
            bad.append(f"fault {r['f']} at {l}.{k[1]}")
        if r.get("x"):
            facts.add((r["x"], l, "EF-027"))
        for c in set(r.get("ch") or []) - {"EF-027"}:
            facts |= {(v["name"], l, c) for _, v, _ in low.targets[k]["rules"]} | {(g["name"], l, c) for g in low.targets[k]["groups"]}
    for i, k in keys.items():
        if k[0] == "consistency":
            facts |= {(f["rule"], f["id"], f["ch"]) for f in result[i] or []}

    def got(l, name, char):
        k = low.key(kind[l], name, char)
        decl = low.member(*k)[1]
        r = rows.get((k, l))
        num = not char and decl["datatype"]["node"] == "Number"
        conv = lambda w: None if w is None else Fraction(w) if num else w
        if r is None:
            i = inputs[l]
            if char:
                return name in i["characteristics"]
            v = i["attributes"].get(name)
            return [(g.get("from", ""), g.get("to", "~"), value(g["value"])) for g in v["timeline"]] if v and "timeline" in v else value(v)
        if "t" in r:
            return canonical([(g["a"], g["b"], conv(g["w"])) for g in r["t"] or []])
        return conv(r["w"])

    for e in case["expected"]:
        k = e["kind"]
        if k in ("attributeValue", "attributeEmpty"):
            g, w = got(e["label"], e["attribute"], False), value(e.get("value"))
            ok = g == w or (w is None and g == [])
        elif k == "attributeTimeline":
            g, w = got(e["label"], e["attribute"], False), canonical([(s.get("from", ""), s.get("to", "~"), value(s["value"])) for s in e["timeline"]])
            ok = g == w
        elif k in ("characteristicPresent", "characteristicAbsent"):
            g, w = got(e["label"], e["characteristic"], True), k.endswith("Present")
            ok = bool(g) == w
        elif k == "consistent":
            g, w, ok = facts, "consistent", not facts
        elif k == "inconsistent":
            g, w = facts, (e.get("rule"), e.get("label"), e.get("code"))
            ok = any(all(y in (None, x) for x, y in zip(f, w)) for f in facts)
        else:
            raise Refuse("expectation " + k)  # outside what this runner compares
        if not ok:
            bad.append(f"{k} {e.get('label', '')}.{e.get('attribute') or e.get('characteristic') or ''}: expected {w}, got {g}")
    return bad


def main(names):
    refused, jobs, bad = collections.defaultdict(list), [], []
    for ir in sorted(GOLDEN.rglob("ir.json")):
        name = str(ir.parent.relative_to(GOLDEN))
        cases = sorted(ir.parent.glob("case*.json"))
        if (names and name not in names) or not cases:
            continue
        try:
            low = Lowering(json.loads(ir.read_text()))
            jobs.append((name, low, low.dmn(), [(c.name, json.loads(c.read_text())) for c in cases]))
        except Refuse as e:
            refused[str(e).split(" not found")[0]].append(name)
    with tempfile.TemporaryDirectory() as tmp:
        t = pathlib.Path(tmp)
        (t / "e.mjs").write_text(EDGE)
        (t / "in.json").write_text(json.dumps([{"xml": x, "cases": [variables(c) for _, c in cs]} for _, _, x, cs in jobs]))
        engine = pathlib.Path(os.environ["EDGE_ENGINE"]) / "node_modules/@open-regels/edge-rule-engine/dist/index.js"
        subprocess.run(["node", t / "e.mjs", engine.as_uri(), t / "in.json", t / "out.json"], check=True)
        edge = json.loads((t / "out.json").read_text())
    played = ncases = differ = 0
    ms, ems = [], []
    for (name, low, xml, cases), er in zip(jobs, edge):
        problems, dep = [], None
        try:
            dep, key = deploy(xml)
            for (cn, c), e in zip(cases, er):
                t0 = time.perf_counter()
                op = post(f"/decision-definition/{key}/evaluate", json.dumps({"variables": variables(c)}).encode())[0]["outcome"]["value"]
                ms.append((time.perf_counter() - t0) * 1000)
                ems.append(e.get("ms", 0))
                problems += [f"{cn} operaton: {p}" for p in compare(c, low, op)]
                problems += [f"{cn} edge: {e['error']}"] if "error" in e else [f"{cn} edge: {p}" for p in compare(c, low, e["value"])]
                differ += e.get("value") != op
                ncases += 1
        except Refuse as e:
            refused[str(e)].append(name)
            continue
        except RuntimeError as e:
            problems.append(f"operaton: {e}")
        finally:
            if dep:
                urllib.request.urlopen(urllib.request.Request(f"{BASE}/deployment/{dep}?cascade=true", method="DELETE"))
        if problems:
            bad.append((name, problems))
        else:
            played += 1
    for n, ps in bad:
        print("FAIL", n, *ps[:4], sep="\n     ")
    print(f"\nplayed {played} goldens ({ncases} cases evaluated on both engines, {differ} results differ between them), "
          f"failed {len(bad)}, refused {sum(map(len, refused.values()))}")
    if ms:
        print(f"per case, median: operaton {sorted(ms)[len(ms) // 2]:.0f} ms over REST, edge {sorted(ems)[len(ems) // 2]:.1f} ms; "
              f"largest model {max(len(j[2]) for j in jobs) // 1024} kB")
    if not names or "-v" in sys.argv:
        for r, ns in sorted(refused.items(), key=lambda x: -len(x[1])):
            print(f"  refused {len(ns):3} {r}")
    elif refused:
        print(dict(refused))
    return bool(bad)


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
