#!/usr/bin/env python3
"""Replay of case files through the generated DMN, on Operaton and on the edge-rule-engine.

    BACKEND=<jar> EDGE_ENGINE=<dir with node_modules/@open-regels/edge-rule-engine> \\
    OPERATON=http://127.0.0.1:8095/engine-rest python3 replay.py [--refused] [--expect <list>] <case zone> [name ...]

A golden case must give exactly its `expected` on both engines, and both the same result. A red case must stop with an
error on both, on the edge-rule-engine with the code of its `expectedFault` (Operaton's REST answer carries no reason).
`--expect` holds the documents that are not played to a list, `<zone> <name> <code>` per line: one that is refused and
not listed, listed and not refused, or refused with another code fails. `--refused` prints the refusals by kind, and
with `--expect` the lines the list should have. Exits non-zero on any miss. The deployments it makes are removed again.
"""
import collections
import concurrent.futures
import json
import os
import pathlib
import re
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import uuid
from fractions import Fraction

BASE = os.environ.get("OPERATON", "http://127.0.0.1:8095/engine-rest")
EDGE = """import fs from 'fs';
const e=await import(process.argv[2]);const jobs=JSON.parse(fs.readFileSync(process.argv[3],'utf8'));const out=[];
for(const j of jobs){let m;try{m=e.parseDmn(j.xml)}catch(x){out.push(j.cases.map(()=>({error:'parse: '+x.message})));continue}
out.push(j.cases.map(v=>{const t=performance.now();try{return {value:e.evaluateRest(m,'outcome',v)[0].outcome.value,ms:performance.now()-t}}catch(x){return {error:String(x.message)}}}))}
fs.writeFileSync(process.argv[4],JSON.stringify(out))"""


# documents this backend answers otherwise, with the reason; counted apart, and an entry that no longer applies fails
KNOWN = {
    "date-with-parts": "FEEL has no date after the year 9999, and a case has the year 12026",
}


class Outside(Exception):
    """an expectation this runner does not compare"""


def post(path, body, ctype="application/json"):
    try:
        with urllib.request.urlopen(urllib.request.Request(BASE + path, body, {"Content-Type": ctype})) as r:
            return json.load(r)
    except urllib.error.HTTPError as e:
        raise RuntimeError(e.read().decode()[:300])


def deploy(xml):
    """each deployment has a tenant of its own: parallel deployments of one decision key collide inside Operaton"""
    b = uuid.uuid4().hex
    part = lambda h, v: f"--{b}\r\nContent-Disposition: form-data; {h}\r\n\r\n{v}\r\n"
    body = part('name="deployment-name"', "uchar-replay") + part('name="tenant-id"', b) + part('name="m"; filename="m.dmn"', xml) + f"--{b}--\r\n"
    d = post("/deployment/create", body.encode(), f"multipart/form-data; boundary={b}")
    return d["id"], next(k for k, v in d["deployedDecisionDefinitions"].items() if v["key"] == "outcome")


def undeploy(dep):
    urllib.request.urlopen(urllib.request.Request(f"{BASE}/deployment/{dep}?cascade=true", method="DELETE"))


def on_operaton(xml, cases):
    """per case (result or None, error or None, milliseconds)"""
    try:
        dep, key = deploy(xml)
    except RuntimeError as e:
        return [(None, f"deploy: {e}", 0)] * len(cases)
    out = []
    try:
        for c in cases:
            t = time.perf_counter()
            try:
                r, e = post(f"/decision-definition/{key}/evaluate", json.dumps({"variables": variables(c)}).encode())[0]["outcome"]["value"], None
            except RuntimeError as x:
                r, e = None, str(x)
            out.append((r, e, (time.perf_counter() - t) * 1000))
    finally:
        undeploy(dep)
    return out


def on_edge(jobs):
    with tempfile.TemporaryDirectory() as tmp:
        t = pathlib.Path(tmp)
        (t / "e.mjs").write_text(EDGE)
        (t / "in.json").write_text(json.dumps([{"xml": x, "cases": [variables(c) for c in cs]} for x, cs in jobs]))
        engine = pathlib.Path(os.environ["EDGE_ENGINE"]) / "node_modules/@open-regels/edge-rule-engine/dist/index.js"
        subprocess.run(["node", t / "e.mjs", engine.as_uri(), t / "in.json", t / "out.json"], check=True)
        # the message quotes the expression, which names codes itself: only what follows it is the reason
        reason = lambda e: e and e.rsplit(".result': ", 1)[-1]
        return [[(r.get("value"), reason(r.get("error")), r.get("ms", 0)) for r in rs] for rs in json.loads((t / "out.json").read_text())]


def variables(case):
    js = lambda v: {"type": "Json", "value": json.dumps(v)}
    return {"instances": js(case["input"]["instances"]), "parameters": js(case["input"]["parameters"]),
            "asOfDate": {"type": "String", "value": case["asOfDate"]}}


def lower(files):
    """per document (dmn, manifest) or its refusal"""
    r = subprocess.run(["java", "-jar", os.environ["BACKEND"], "--batch", *map(str, files)], check=True, capture_output=True, text=True, encoding="utf-8")
    return [json.loads(x) for x in r.stdout.splitlines()]


def inside(v):
    """a list, a record or a constructor value of a case as the DMN holds it, names folded"""
    (k, x), *payload = v.items()
    if k == "w": # laid by a creation
        return x
    if k == "list":
        return [inside(y) for y in x]
    if k == "struct":
        return {norm(n): inside(y) for n, y in x.items()}
    if k == "constructor":
        return {"c": norm(x), "p": inside(payload[0][1]) if payload else None}
    return value(v)


def plain(w):
    """a value that the DMN gives, with the numbers inside a list, a record or a constructor value as numbers"""
    if isinstance(w, dict):
        return {k: plain(x) for k, x in w.items()} | ({"c": w["c"]} if w.keys() == {"c", "p"} else {})
    if isinstance(w, list):
        return [plain(x) for x in w]
    return Fraction(w) if isinstance(w, str) and re.fullmatch(r"-?(0|[1-9]\d*)(\.\d+)?(/\d+)?", w) else w


def value(v):
    if v is None:
        return None
    if v.keys() & {"list", "struct", "constructor", "w"}:
        return inside(v)
    if len(v) > 1:
        raise Outside("a case value with a unit")
    (k, x), = v.items()
    if x is None:
        return None
    return Fraction(x) if k == "number" else x + ".000" if k == "dateTime" and len(x) == 19 else x


class Segments(list):
    """a timeline, told apart from a list value"""


def canonical(segs):
    out = Segments()
    for a, b, w in segs:
        if out and out[-1][1] == a and out[-1][2] == w:
            out[-1] = (out[-1][0], b, w)
        else:
            out.append((a, b, w))
    return out


def norm(name):
    """a name as names are compared: without regard to case and to the length of white space"""
    return " ".join(name.split()).lower()


def with_cells(attributes):
    """input attributes by their compared name, a cell as an attribute of its own"""
    out = {}
    for n, v in (attributes or {}).items():
        out |= {norm(f"{n}[{', '.join(c['labels'])}]"): c["value"] for c in v["cells"]} if "cells" in v else {norm(n): v}
    return out


def links(ir, case, manifest, result):
    """per fact type of two roles the pairs of labels in the order of its roles: those of the input and those a creation lays"""
    types, out = {norm(t["name"]): t for t in ir["model"]["objectTypes"]}, collections.defaultdict(set)

    def chain(t):
        while t:
            yield norm(t)
            t = types[norm(t)].get("supertype")

    mutual = {f["name"] for f in ir["model"].get("factTypes", []) if f.get("reciprocal")}
    for f in ir["model"].get("factTypes", []):
        roles = f["roles"] * (2 if f.get("reciprocal") else 1) # its one role is on both sides
        for i in range(2 if len(roles) == 2 else 0):
            near, far = roles[i], roles[1 - i]
            for o in case["input"]["instances"]:
                if norm(near["objectType"]) in chain(o["objectType"]):
                    out[f["name"]] |= {(o["label"], x) if i == 0 else (x, o["label"]) for n, xs in o["roles"].items() if norm(n) in {norm(far["name"]), norm(far.get("plural") or far["name"])} for x in xs}
        if f.get("reciprocal"):
            out[f["name"]] |= {p[::-1] for p in out[f["name"]]}
    for d, m in manifest.items():
        for r in (result[d] or []) if "links" in m else []:
            if l := m["links"][r["v"]]:
                pair = r["of"], r.get("to", r.get("label"))
                out[l["fact"]].add(pair if l["of"] == 0 else pair[::-1])
                if l["fact"] in mutual:
                    out[l["fact"]].add(pair if l["of"] else pair[::-1])
    return out


def chain(ir, t):
    """a type and its supertypes, as declared"""
    types = {norm(t["name"]): t for t in ir["model"]["objectTypes"]}
    while t:
        yield types[norm(t)]
        t = types[norm(t)].get("supertype")


def open_member(ir, instance, name, char):
    """whether a member that no decision gives is open: the case says nothing of it and its input is not complete (ch. 1.5)"""
    if ir.get("inferFromEmpty") is not False:
        return False
    decl = next(x for t in chain(ir, instance["objectType"]) for x in t["characteristics" if char else "attributes"] if norm(x["name"]) == norm(name))
    stated = instance["characteristics"] + instance.get("characteristicsAbsent", []) if char else [*instance["attributes"], *instance.get("attributesEmpty", [])]
    return not decl.get("complete") and norm(name) not in map(norm, stated)


def open_role(ir, instance, fact, i, filled):
    """whether the role `i` of a relation is open on an object with the links `filled` there (ch. 1.5)"""
    far = fact["roles"][i]
    if ir.get("inferFromEmpty") is not False or fact.get("reciprocal") or far.get("complete") or filled and not far.get("many"):
        return False
    return not {norm(far["name"]), norm(far.get("plural") or far["name"])} & set(map(norm, instance.get("rolesClosed" if far.get("many") else "rolesEmpty", [])))


def compare(ir, case, manifest, result):
    """the expectations of a case that the result misses"""
    types = {norm(t["name"]): t for t in ir["model"]["objectTypes"]}
    inputs = {i["label"]: i for i in case["input"]["instances"]}
    rows, facts, bad = {}, set(), []
    inputs |= {r["label"]: r for d, m in manifest.items() if "creation" in m for r in result[d] or []}
    groups = {(norm(g["subject"]), norm(g.get("attribute") or g["characteristic"])): f"{g['subject']}.{g.get('attribute') or g['characteristic']}" for g in ir["rules"].get("prioritizedDefaults", [])}
    for d, m in manifest.items():
        for r in result[d] or []:
            if "creation" in m:
                facts |= {(r["r"], r["of"], c) for c in r["ch"] or []}
                continue
            if "factCreation" in m:
                continue
            if "consistency" in m:
                facts.add((r["rule"], r["id"], r["ch"]))
                continue
            char = "characteristic" in m
            rows[m["type"], norm(m["characteristic"] if char else m["attribute"]), char, r["id"]] = r
            if r.get("x"):
                facts.add((r["x"], r["id"], "EF-027"))
            # what a defaults group deposits stands under the member it writes (ch. 7.9)
            group = groups.get((norm(m["type"]), norm(m["characteristic"] if char else m["attribute"])))
            facts |= {(f, r["id"], c) for f in ([group] if group else m["forms"]) for c in set(r.get("ch") or []) - {"EF-027"}}

    def got(l, name, char):
        t = types[norm(inputs[l]["objectType"])]
        while True:
            decl = next((x for x in t["characteristics" if char else "attributes"] if norm(x["name"]) in (norm(name), norm(name).partition("[")[0])), None)
            if decl:
                break
            t = types[norm(t["supertype"])]
        r = rows.get((t["name"], norm(name), char, l))
        conv = lambda w: Fraction(w) if w is not None and not char and decl["datatype"]["node"] == "Number" else w
        if r is None:
            if char:
                return norm(name) in map(norm, inputs[l]["characteristics"])
            v = with_cells(inputs[l]["attributes"]).get(norm(name))
            return Segments((g.get("from", ""), g.get("to", "~"), value(g["value"])) for g in v["timeline"]) if v and "timeline" in v else value(v)
        if "t" in r:
            return canonical([(g["a"], g["b"], conv(g["w"])) for g in r["t"] or []])
        return conv(r["w"])

    def is_open(l, name, char):
        for t in chain(ir, inputs[l]["objectType"]):
            if r := rows.get((t["name"], norm(name), char, l)):
                return r.get("o") is True
        return open_member(ir, inputs[l], name, char)

    laid = links(ir, case, manifest, result)

    def filled(l, ref):
        """what the links give a role of an object; the name of a role is matched with its plural"""
        near = set()
        t = inputs[l]["objectType"]
        while t:
            near.add(norm(t))
            t = types[norm(t)].get("supertype")
        name, fact = (ref["role"], ref.get("factType")) if isinstance(ref, dict) else (ref, None)
        hits = [(f, i) for f in ir["model"]["factTypes"] for i, r in enumerate(f["roles"]) if (len(f["roles"]) == 2 or f.get("reciprocal")) and norm(name) in (norm(r["name"]), norm(r.get("plural") or ""))
                and norm(f["roles"][len(f["roles"]) - 1 - i]["objectType"]) in near and fact in (None, f["name"])]
        if len(hits) != 1:
            raise Outside("a role that names " + str(len(hits)) + " relations")
        (f, i), = hits
        to = sorted(p[i] for p in laid[f["name"]] if p[1 - i] == l)
        return to, open_role(ir, inputs[l], f, i, to)

    for e in case["expected"]:
        k = e["kind"]
        if k in ("attributeValue", "attributeEmpty", "cellValue", "cellEmpty"):
            g, w = got(e["label"], e["attribute"] + (f"[{', '.join(e['labels'])}]" if "labels" in e else ""), False), value(e.get("value"))
            if isinstance(g, (dict, list)): # one text per number, whatever its number of zeros
                g, w = plain(g), plain(w)
            ok = g == w or (w is None and isinstance(g, Segments) and not g)
            ok = ok and not is_open(e["label"], e["attribute"], False)
        elif k == "attributeTimeline":
            g, w = got(e["label"], e["attribute"], False), canonical([(s.get("from", ""), s.get("to", "~"), value(s["value"])) for s in e["timeline"]])
            ok = g == w
        elif k in ("characteristicPresent", "characteristicAbsent"):
            g, w = got(e["label"], e["characteristic"], True), k.endswith("Present")
            ok = bool(g) == w and not is_open(e["label"], e["characteristic"], True)
        elif k in ("attributeOpen", "characteristicOpen"):
            char = k.startswith("characteristic")
            g, w = is_open(e["label"], e["characteristic" if char else "attribute"], char), True
            ok = g and not got(e["label"], e["characteristic" if char else "attribute"], char)
        elif k == "roleOpen":
            (_, g), w = filled(e["label"], e["role"]), True
            ok = g
        elif k in ("roleTarget", "roleCount", "roleEmpty"):
            g, unsettled = filled(e["label"], e["role"])
            w = {"roleTarget": e.get("target"), "roleCount": e.get("count"), "roleEmpty": 0}[k]
            ok = not unsettled and (g == [w] if k == "roleTarget" else len(g) == w)
        elif k == "consistent":
            g, w, ok = facts, "consistent", not facts
        elif k == "inconsistent":
            g, w = facts, (e.get("rule"), e.get("label"), e.get("code"))
            ok = any(all(y in (None, x) for x, y in zip(f, w)) for f in facts)
        else:
            raise Outside("expectation " + k)
        if not ok:
            bad.append(f"{k} {e.get('label', '')}.{e.get('attribute') or e.get('characteristic') or ''}: expected {w}, got {g}")
    return bad


def held(listed, zone, refused, names):
    """the list of documents that are not played, against those that are not: (differences, the lines it should have)"""
    key = zone.resolve().relative_to(pathlib.Path(__file__).resolve().parents[3]).as_posix()
    now = {n: (re.match(r"DMN-\d+", r) or ["RUNNER"])[0] for r, ns in refused.items() for n in ns}
    rows = [x.split() for x in pathlib.Path(listed).read_text().splitlines() if x and not x.startswith("#")]
    if any(len(r) != 3 for r in rows) or len({(z, n) for z, n, _ in rows}) < len(rows):
        sys.exit(f"{listed}: a line that is not <zone> <name> <code>, or a document named twice")
    then = {n: c for z, n, c in rows if z == key and (not names or n in names)}
    return ([f"{key} {n}: the list says {then.get(n, 'played')}, now {now.get(n, 'played')}" for n in sorted(now.keys() | then.keys()) if now.get(n) != then.get(n)],
            [f"{key} {n} {c}" for n, c in sorted(now.items())])


def main(args):
    show = "--refused" in args
    listed = None
    if "--expect" in args:
        i = args.index("--expect")
        listed = args[i + 1]
        args = args[:i] + args[i + 2:]
    zone, *names = [a for a in args if a != "--refused"]
    zone = pathlib.Path(zone)
    docs = [(str(p.parent.relative_to(zone)), p, sorted(p.parent.glob("case*.json"))) for p in sorted(zone.rglob("ir.json"))]
    docs = [d for d in docs if d[2] and (not names or d[0] in names)]
    if not docs:
        sys.exit("no case files")
    refused, jobs = collections.defaultdict(list), []
    for (name, p, cs), low in zip(docs, lower([d[1] for d in docs]), strict=True):
        if "refusal" in low:
            refused[low["refusal"]].append(name)
        else:
            jobs.append((name, json.loads(p.read_text()), low, [(c.name, json.loads(c.read_text())) for c in cs]))
    args = [(low["dmn"], [c for _, c in cs]) for _, _, low, cs in jobs]
    with concurrent.futures.ThreadPoolExecutor(4) as pool:
        operaton = list(pool.map(lambda a: on_operaton(*a), args))
    failed = played = known = ncases = 0
    ms = collections.defaultdict(list)
    for (name, ir, low, cases), ops, eds in zip(jobs, operaton, on_edge(args)):
        problems = []
        try:
            for (cn, c), op, ed in zip(cases, ops, eds):
                fault = c.get("expectedFault")
                for engine, (r, err, t) in (("operaton", op), ("edge", ed)):
                    ms[engine].append(t)
                    if fault:
                        if err is None:
                            problems.append(f"{cn} {engine}: no error, expected {fault['code']}")
                        elif engine == "edge" and fault["code"] not in err:
                            problems.append(f"{cn} edge: expected {fault['code']}, got {err[-200:]}")
                    elif err:
                        problems.append(f"{cn} {engine}: {err[-200:]}")
                    else:
                        problems += [f"{cn} {engine}: {p}" for p in compare(ir, c, low["manifest"], r)]
                if op[0] != ed[0]:
                    problems.append(f"{cn}: the two engines give different results")
                ncases += 1
        except Outside as e:
            refused[f"runner: {e}"].append(name)
            continue
        if name in KNOWN:
            if problems:
                known += 1
                continue
            problems = ["a stale entry in KNOWN"]
        if problems:
            failed += 1
            print("FAIL", name, *problems[:4], sep="\n     ")
        else:
            played += 1
    print(f"{zone.name}: played {played} ({ncases} cases on both engines), failed {failed}, known {known}, refused {sum(map(len, refused.values()))}; "
          + ", ".join(f"{k} {sorted(v)[len(v) // 2]:.1f} ms" for k, v in ms.items()) + " per case (median)")
    if listed:
        moved, lines = held(listed, zone, refused, names)
        print(*("MOVED " + m for m in moved), *(lines if show else []), sep="\n")
        return failed > 0 or bool(moved)
    if show:
        kinds = collections.Counter()
        for r, ns in refused.items():
            kinds[r.split(" (")[0]] += len(ns)
        for r, n in kinds.most_common():
            print(f"  {n:4} {r}")
    return failed > 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
