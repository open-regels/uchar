#!/usr/bin/env python3
"""Random cases for IR documents, through uchar's reference interpreter and through the generated DMN on both engines.

    BACKEND=<jar> EDGE_ENGINE=<dir with node_modules/@open-regels/edge-rule-engine> \\
    OPERATON=http://127.0.0.1:8095/engine-rest \\
    python3 differential.py [--cases <n>] [--seed <n>] [--control] <ir.json | dir> ...

Per case the end states (RUNTIME-SEMANTICS ch. 5.12a) are compared: every object with its type, those a creation made
included, every attribute and characteristic that holds, every link and every code of the channel. Where one stops on a
fault the other must stop too, on the edge-rule-engine with the same EF code.
A document that the backend refuses is counted. Parameters and the evaluation date come from the case files beside the
document, varied. Needs the interpreter, built with dune (scripts/check-oracle.sh). `--control` alters one number of
every case on the DMN side, which must show (a rule may write over it). Exits non-zero on any difference.
"""
import argparse
import calendar
import collections
import concurrent.futures
import datetime
import json
import os
import pathlib
import random
import re
import subprocess
import itertools
import sys
import tempfile
from fractions import Fraction

import replay

ROOT = pathlib.Path(__file__).resolve().parents[3]
RUNNER = ROOT / "_build/default/ref/bin/runner.exe"
OBJECT = r'(?:«".*?"»\()*"[^"]*"(?:\)#\d+)*'
# limits of FEEL and of the engines that the design note names: the DMN stops where uchar goes on
LIMIT = "DMN-LIMIT"


def same(a, b):
    return a.lower() == b.lower()


def nodes(x):
    if isinstance(x, dict):
        yield x
    for y in x.values() if isinstance(x, dict) else x if isinstance(x, list) else ():
        yield from nodes(y)


def wall(day, facet):
    """the first day of the period that holds the day, on the grid of the facet (ch. 3.2)"""
    g, start, d = facet["granularity"], facet.get("fixedStart"), datetime.date.fromisoformat(day)
    if g == "day":
        return day
    k = {"month": 1, "quarter": 3, "year": 12}.get(g)
    if facet.get("count", 1) != 1 or start is None and g not in ("month", "year"):
        raise replay.Outside("a grid of " + g)
    a = datetime.date.fromisoformat("2000" + start[1:] if (start or "").startswith("--") else start or "2000-01-01")
    if k is None:
        return (d - datetime.timedelta((d - a).days % 7)).isoformat()

    def at(i):
        y, m = divmod(a.year * 12 + a.month - 1 + i * k, 12)
        return datetime.date(y, m + 1, min(a.day, calendar.monthrange(y, m + 1)[1]))
    i = (d.year * 12 + d.month - a.year * 12 - a.month) // k
    return at(i if at(i) <= d else i - 1).isoformat()


class Generator:
    def __init__(self, ir, cases, rnd):
        self.ir, self.model, self.rnd, self.cases = ir, ir["model"], rnd, cases
        self.types = {t["name"].lower(): t for t in self.model["objectTypes"]}
        made = {v["target"]["attribute"].lower() for r in ir["rules"].get("rules", []) for v in r["versions"] if v.get("kind") == "characteristic"}
        # the name of each version of a creation in the end state: a form with several numbers them
        self.creations = [c["name"] + (f" #{i + 1}" if len(c["versions"]) > 1 else "") for c in ir["rules"].get("objectCreations", []) for i in range(len(c["versions"]))]
        # a subject's own total reads the value of one period, where every other reader takes a timeline (ch. 3.6)
        derived = {str(v["target"].get("attribute")).lower() for x in ir["rules"].get("rules", []) for v in x["versions"]}
        self.single = {n["arguments"][0]["attribute"].lower() for n in nodes(ir["rules"]) if n.get("kind") == "total" and not {"sourceRole", "sourcePath", "filter"} & set(n) and len(n["arguments"]) == 1 and n["arguments"][0]["node"] == "AttributeReference" and isinstance(n["arguments"][0]["attribute"], str)} - derived
        self.made = made | {g["characteristic"].lower() for g in ir["rules"].get("prioritizedDefaults", []) if "characteristic" in g}

    def chain(self, name):
        out = []
        while name:
            t = self.types[name.lower()]
            out.append(t)
            name = t.get("supertype")
        return out

    def cells(self, attribute):
        dims = {d["name"].lower(): d["labels"] for d in self.model["dimensions"]}
        return [list(ls) for ls in itertools.product(*(dims[d.lower()] for d in attribute["dimensions"]))]

    def day(self):
        return (datetime.date(2024, 1, 1) + datetime.timedelta(self.rnd.randrange(1200))).isoformat()

    def value(self, dt):
        r, node = self.rnd, dt["node"]
        if node == "Number":
            k = 0 if dt.get("whole") else dt.get("decimals") or 0
            n = r.choice([0, 1, r.randrange(12), r.randrange(100), r.randrange(5000)]) * (10 ** k) + (r.randrange(10 ** k) if r.random() < .6 else 0)
            if dt.get("sign") not in ("nonNegative", "positive") and r.random() < .1:
                n = -n
            s = str(abs(n)).rjust(k + 1, "0")
            return {"number": ("-" if n < 0 else "") + (s[:-k] + "." + s[-k:] if k else s)}
        if node == "Date" and dt.get("precision") == "millisecond":
            time = r.choice(["00:00:00", "23:59:59.999", f"{r.randrange(24):02}:{r.randrange(60):02}:{r.randrange(60):02}", f"{r.randrange(24):02}:30:00.{r.randrange(1000):03}"])
            return {"dateTime": self.day() + "T" + time}
        if node == "Date":
            return {"date": self.day()}
        if node == "Text":
            return {"text": r.choice(["een", "twee", "0123"])}
        if node == "Boolean":
            return {"boolean": r.random() < .5}
        if node == "Enumeration":
            return {"enumeration": r.choice(dt["values"])}
        if node == "ListType":
            return {"list": [self.value(dt["element"]) for _ in range(r.choice([0, 1, 2, 3, 5]))]}
        if node == "StructType":
            return {"struct": {f["name"]: self.value(f["datatype"]) for f in dt["fields"]}}
        if node == "SumType":
            c = r.choice(dt["constructors"])
            return {"constructor": c["name"], **({"payload": self.value(c["payload"])} if c.get("payload") else {})}
        raise replay.Outside("a value of " + node)

    def periods(self, facet, closed):
        """disjoint periods on the grid of the facet"""
        r = self.rnd
        if any(t.get("variableStart") and t["name"].lower().endswith(facet.get("timelineName", "-").lower()) for t in self.model.get("timelines", [])):
            raise replay.Outside("a timeline with a start per object")
        days = sorted({wall(self.day(), facet) for _ in range(r.randrange(2, 6))})
        cuts = days if closed else ([None] if r.random() < .3 else []) + days + ([None] if r.random() < .3 else [])
        return [{**({"from": a} if a else {}), **({"to": b} if b else {})} for a, b in zip(cuts, cuts[1:]) if r.random() < .8]

    def instance(self, label, t):
        o = {"label": label, "objectType": t, "attributes": {}, "roles": {}, "characteristics": []}
        for d in self.chain(t):
            for a in d.get("attributes", []):
                if a.get("dimensions"):
                    cells = [{"labels": ls, "value": self.value(a["datatype"])} for ls in self.cells(a) if self.rnd.random() < .6]
                    self.rnd.shuffle(cells)
                    if cells:
                        o["attributes"][a["name"]] = {"cells": cells}
                    continue
                if self.rnd.random() < .25:
                    continue
                if a.get("timeline") and a["name"].lower() in self.single and self.rnd.random() < .97:
                    o["attributes"][a["name"]] = self.value(a["datatype"])
                elif a.get("timeline"):
                    segs = [{**p, "value": self.value(a["datatype"])} for p in self.periods(a["timeline"], False)]
                    if segs:
                        o["attributes"][a["name"]] = {"timeline": segs}
                else:
                    o["attributes"][a["name"]] = self.value(a["datatype"])
            for c in d.get("characteristics", []):
                if c.get("timeline"):
                    ps = [] if c["name"].lower() in self.made else self.periods(c["timeline"], True)
                    if ps:
                        o.setdefault("characteristicTimelines", {})[c["name"]] = ps
                elif self.rnd.random() < .4:
                    o["characteristics"].append(c["name"])
        return o

    def relations(self, holder, name):
        """how many relations a role name can mean on an object"""
        near = [t["name"].lower() for t in self.chain(holder["objectType"])]
        return sum(near.count(f["roles"][i]["objectType"].lower()) for f in self.model["factTypes"] for i in range(len(f["roles"]))
                   if replay.norm(name) in (replay.norm(f["roles"][-1 - i]["name"]), replay.norm(f["roles"][-1 - i].get("plural") or "")))

    def spellings(self, name):
        return {n for f in self.model["factTypes"] for q in f["roles"] if same(q["name"], name) for n in (q["name"], q.get("plural"))}

    def case(self):
        r = self.rnd
        objects = [self.instance(f"{t['name'][0]}{i}{n}", t["name"]) for i, t in enumerate(self.model["objectTypes"]) for n in range(r.choice([0, 1, 1, 2, 3]))]
        fits = lambda role: [o for o in objects if any(same(t["name"], role["objectType"]) for t in self.chain(o["objectType"]))]
        for f in self.model.get("factTypes", []):
            a, b = f["roles"] * (2 if f.get("reciprocal") else 1)
            taken = collections.Counter()
            for x in fits(a):
                for y in fits(b):
                    if x is y or f.get("reciprocal") and (x["label"] > y["label"] or not a.get("many") and (taken["b", x["label"]] or taken["a", y["label"]])) or r.random() < .5 or not b.get("many") and taken["a", x["label"]] or not a.get("many") and taken["b", y["label"]]:
                        continue
                    taken["a", x["label"]] += 1
                    taken["b", y["label"]] += 1
                    ways = [(h, n, o) for h, role, o in ((x, b, y), (y, a, x)) for n in {role["name"], role.get("plural") or role["name"]} if self.relations(h, n) == 1
                            and h["roles"].keys() & self.spellings(role["name"]) <= {n}] # one role name under one key
                    if not ways:
                        continue
                    holder, name, other = r.choice(sorted(ways, key=lambda w: (w[0]["label"], w[1])))
                    if any(other["label"] in ls for ls in holder["roles"].values()) and f.get("reciprocal"):
                        continue
                    holder["roles"].setdefault(name, []).append(other["label"])
        if self.ir.get("inferFromEmpty") is False:
            self.state(objects)
        like = r.choice(self.cases)
        parameters = {}
        for k, v in like["input"]["parameters"].items():
            decl = next(p for p in self.model["parameters"] if same(p["name"], k))
            parameters[k] = v if "timeline" in v or r.random() < .5 else self.value(decl["datatype"])
        day = like["asOfDate"] if like["asOfDate"] is None or r.random() < .5 else self.day()
        return {"format": "uchar-case-v0", "asOfDate": day, "input": {"instances": objects, "parameters": parameters}, "expected": [{"kind": "consistent"}]}


    def state(self, objects):
        """what a case can say about members and roles without a value or a link (ch. 1.5), at random"""
        r = self.rnd
        linked = {(f, i, p[i]) for f, ps in replay.links(self.ir, {"input": {"instances": objects}}, {}, {}).items() for p in ps for i in range(2)}
        for o in objects:
            chain = self.chain(o["objectType"])
            o["attributesEmpty"] = [a["name"] for t in chain for a in t.get("attributes", []) if a["name"] not in o["attributes"] and r.random() < .4]
            o["characteristicsAbsent"] = [c["name"] for t in chain for c in t.get("characteristics", []) if c["name"] not in o["characteristics"] and r.random() < .6]
            o["rolesEmpty"], o["rolesClosed"] = [], []
            for f, i, far in self.sides(o):
                name = r.choice([far["name"], far.get("plural") or far["name"]])
                if self.relations(o, name) == 1 and r.random() < .5 and (far.get("many") or (f["name"], i, o["label"]) not in linked):
                    o["rolesClosed" if far.get("many") else "rolesEmpty"].append(name)

    def sides(self, o):
        """the relations of an object that is no made one: the fact type, the place of its own role and the role opposite"""
        near = {t["name"].lower() for t in self.chain(o["objectType"])}
        return [(f, i, f["roles"][1 - i]) for f in self.model.get("factTypes", []) if len(f["roles"]) == 2 and not f.get("reciprocal") for i in range(2) if f["roles"][i]["objectType"].lower() in near]


def scalar(text):
    """a value of the canonical text of ch. 5.12"""
    if re.fullmatch(r"-?\d+(\.\d+)?(/\d+)?", text):
        return Fraction(text)
    if re.fullmatch(r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(\.\d+)?", text):
        return (text + ("" if "." in text else ".")).ljust(23, "0")
    return {"true": True, "false": False}.get(text, json.loads(text) if text.startswith('"') else text)


TOKEN = re.compile(r'\s*("(?:[^"\\]|\\.)*"|[\[\]{}(),=]|[^\s\[\]{}(),="]+)')


def parsed(text):
    """a list, a record or a constructor value of the canonical text of ch. 5.12, in the form of `comparable`"""
    tokens = TOKEN.findall(text)[::-1]

    def one():
        t = tokens.pop()
        if t == "[":
            out = []
            while tokens[-1] != "]":
                out.append(one())
                tokens[-1] == "," and tokens.pop()
            tokens.pop()
            return out
        if t == "{":
            out = {}
            while tokens[-1] != "}":
                name = json.loads(tokens.pop())
                assert tokens.pop() == "="
                out[replay.norm(name)] = one()
                tokens[-1] == "," and tokens.pop()
            tokens.pop()
            return out
        w = scalar(t)
        if isinstance(w, str) and tokens and tokens[-1] == "(":
            tokens.pop()
            out = {"c": replay.norm(w), "p": one()}
            assert tokens.pop() == ")"
            return out
        if isinstance(w, Fraction) and tokens and tokens[-1][0] == '"': # its unit
            tokens.pop()
        return comparable(w)
    out = one()
    assert not tokens, text
    return out


def comparable(w):
    """a nested value with names and texts folded, since the text of ch. 5.12 writes a constructor without a payload as a text"""
    if isinstance(w, dict):
        return w["c"] if w.keys() == {"c", "p"} and w["p"] is None else {k: comparable(x) for k, x in w.items()}
    if isinstance(w, list):
        return [comparable(x) for x in w]
    return replay.norm(w) if isinstance(w, str) else w


# a member that is neither filled nor settled empty (ch. 1.5)
OPEN = ("open",)
NESTED = {"ListType", "StructType", "SumType"}


def nested(ir, cache={}):
    """the names of the attributes that hold a list, a record or a constructor value"""
    if ir not in cache:
        cache[ir] = {a["name"].lower() for t in json.loads(pathlib.Path(ir).read_text())["model"]["objectTypes"] for a in t.get("attributes", []) if a["datatype"]["node"] in NESTED}
    return cache[ir]


def reference(ir, case):
    """the end state (objects, values, codes) or the codes of the fault"""
    with tempfile.NamedTemporaryFile("w", suffix=".json") as f:
        json.dump(case, f)
        f.flush()
        r = subprocess.run([RUNNER, "--end-state", ir, f.name], capture_output=True, text=True, encoding="utf-8")
    lines = [x[6:] for x in r.stdout.splitlines() if x.startswith("state ")]
    if not lines:
        text = r.stdout + r.stderr
        if case["input"]["instances"] and "EF-" not in text and "CODE" not in text:
            raise RuntimeError(text[-600:])
        return None if text.strip() and "EF-" in text else ({}, {}, set(), set()), text
    objects, values, codes, links = {}, {}, set(), set()
    for x in lines:
        kind, rest = x.split(" ", 1)
        if kind == "link":
            m = re.fullmatch(f'("(?:[^"\\\\]|\\\\.)*") ("(?:[^"\\\\]|\\\\.)*") ({OBJECT}|open) ("(?:[^"\\\\]|\\\\.)*") ({OBJECT}|open)', rest)
            ends = (m[3], m[5]) if m[2] != m[4] else sorted((m[3], m[5])) # one role on both sides: a link that runs both ways
            links.add((json.loads(m[1]), *ends))
            continue
        m = re.match(f"({OBJECT}) (.*)$", rest)
        if kind == "object":
            objects[m[1]] = json.loads(m[2])
        elif kind == "attribute":
            n = re.match(r'("(?:[^"\\]|\\.)*") (.*)$', m[2])
            key = (m[1], False, json.loads(n[1]).lower())
            if c := re.match(r'(\["(?:[^"\\]|\\.)*"(?:, "(?:[^"\\]|\\.)*")*\]) (.*)$', n[2]):
                n, key = c, (*key[:2], f"{key[2]}[{', '.join(json.loads(c[1]))}]".lower())
            if n[2] == "open":
                values[key] = OPEN
            elif key[2] in nested(ir):
                values[key] = parsed(n[2])
            elif n[2].startswith("[["):
                body = n[2][:n[2].rindex("]]") + 2]
                values[key] = replay.canonical([("" if a == "-" else a, "~" if b == "-" else b, scalar(w)) for a, b, w in re.findall(r"\[+(\S+) (\S+) (.*?)\](?=,|\])", body)])
            else:
                values[key] = scalar(re.sub(r'(?<=\d) "[^"]*"$', "", n[2]))
        elif kind == "characteristic":
            n = re.match(r'("(?:[^"\\]|\\.)*")(?: (.*))?$', m[2])
            values[m[1], True, json.loads(n[1]).lower()] = True if n[2] is None else OPEN if n[2] == "open" else [(a, b) for a, b in re.findall(r"\[+(\S+) (\S+) empty\]", n[2])]
        elif kind == "channel":
            m = re.fullmatch(f'"(?:[^"\\\\]|\\\\.)*" ({OBJECT}) (\\S+)', rest)
            codes |= {(m[1], c) for c in m[2].split(",")}
        else:
            raise RuntimeError("a line that is not understood: " + x)
    return (objects, values, codes, links), ""


def generated(gen, case, manifest, result):
    """the same end state from the outcome of the DMN, and apart from it the codes that a creation deposits"""
    objects = {i["label"]: i for i in case["input"]["instances"]}
    names = {l: json.dumps(l, ensure_ascii=False) for l in objects}
    made = [r for d, m in manifest.items() if "creation" in m for r in result[d] or []]
    while any(r["label"] not in names for r in made):
        for r in made:
            if r["of"] in names:
                names[r["label"]] = f"«{json.dumps(gen.creations[r['v']], ensure_ascii=False)}»({names[r['of']]})#1"
    objects |= {r["label"]: r for r in made}
    rows, codes, values = {}, set(), {}
    for d, m in manifest.items():
        if "links" in m:
            continue
        for r in result[d] or []:
            for c in [r["ch"]] if "consistency" in m else r["ch"] or []:
                codes.add((names[r["id"]], c))
            if "consistency" not in m:
                rows[m["type"], "characteristic" in m, (m.get("attribute") or m.get("characteristic")).lower(), r["id"]] = r
    mutual = {f["name"] for f in gen.model.get("factTypes", []) if f.get("reciprocal")} # a link that runs both ways is written once
    for l, o in objects.items():
        given = replay.with_cells(o["attributes"])
        for t in gen.chain(o["objectType"]):
            for char, kind in ((False, "attributes"), (True, "characteristics")):
                for a in [{**a, "name": f"{a['name']}[{', '.join(ls)}]"} for a in t.get(kind, []) if a.get("dimensions") for ls in gen.cells(a)] + [a for a in t.get(kind, []) if not a.get("dimensions")]:
                    r, name = rows.get((t["name"], char, a["name"].lower(), l)), a["name"]
                    number = not char and a["datatype"]["node"] == "Number"
                    conv = lambda w: Fraction(w) if number and w is not None else w
                    if r is not None:
                        v = [(g["a"], g["b"], conv(g["w"])) for g in r["t"] or []] if "t" in r else conv(r["w"])
                    elif char:
                        ps = (o.get("characteristicTimelines") or {}).get(name)
                        v = [(g["from"], g["to"], True) for g in ps] if ps else name in (o["characteristics"] or [])
                    else:
                        v = given.get(name.lower())
                        if v and "timeline" in v:
                            v = [(g.get("from", ""), g.get("to", "~"), replay.value(g["value"])) for g in v["timeline"] or []]
                        elif v:
                            v = replay.value(v)
                            if a.get("timeline") and case["asOfDate"]: # uchar shows the value of the period as its segment
                                days = [wall((datetime.date.fromisoformat(case["asOfDate"]) + datetime.timedelta(i)).isoformat(), a["timeline"]) for i in range(367)]
                                v = [(days[0], next(d for d in days if d != days[0]), v)]
                    if not char and a["datatype"]["node"] in NESTED:
                        v = comparable(replay.plain(v))
                    elif isinstance(v, list):
                        v = replay.canonical(v)
                        if char:
                            v = replay.Segments((x, y) for x, y, _ in v)
                    if gen.ir.get("inferFromEmpty") is False and (r["o"] if r is not None else replay.open_member(gen.ir, o, a["name"], char)):
                        v = OPEN if v in (None, False) else ("open with a value", v)
                    if v is not None and not (isinstance(v, replay.Segments) and not v) and not (char and v is False):
                        values[names[l], char, name.lower()] = v
    laid = replay.links(gen.ir, case, manifest, result)
    pairs = {(f, *(sorted((names[x], names[y])) if f in mutual else (names[x], names[y]))) for f, ps in laid.items() for x, y in ps}
    for l, o in objects.items():
        for f, i, _ in gen.sides(o):
            if replay.open_role(gen.ir, o, f, 1 - i, [p for p in laid[f["name"]] if p[i] == l]):
                pairs.add((f["name"], names[l], "open") if i == 0 else (f["name"], "open", names[l]))
    return {names[l]: o["objectType"] for l, o in objects.items()}, values, codes, pairs, {(names[r["of"]], c) for r in made for c in r["ch"] or []}


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--cases", type=int, default=20)
    p.add_argument("--seed", type=int, default=1)
    p.add_argument("--control", action="store_true")
    p.add_argument("paths", nargs="+", type=pathlib.Path)
    a = p.parse_args()
    files = [f for x in a.paths for f in ([x] if x.is_file() else sorted(x.rglob("ir.json")))]
    skipped, jobs = collections.Counter(), []
    for f, low in zip(files, replay.lower(files), strict=True):
        cases = [json.loads(c.read_text()) for c in sorted(f.parent.glob("case*.json"))]
        if "refusal" in low or not cases:
            skipped["refused" if "refusal" in low else "without a case file"] += 1
            continue
        gen = Generator(json.loads(f.read_text()), cases, random.Random(f"{a.seed} {f.parent.name}"))
        try:
            jobs.append((f, low, gen, [gen.case() for _ in range(a.cases)]))
        except replay.Outside as e:
            skipped[str(e)] += 1
    if not jobs:
        sys.exit("no document to compare")
    with concurrent.futures.ThreadPoolExecutor(4) as pool:
        refs = [list(pool.map(lambda c, f=f: reference(f, c), cs)) for f, _, _, cs in jobs]
        if a.control:
            for c in (c for _, _, _, cs in jobs for c in cs):
                numbers = [v for o in c["input"]["instances"] for v in o["attributes"].values() if "number" in v]
                if numbers:
                    numbers[-1]["number"] = "7654"
        runs = [(low["dmn"], cs) for _, low, _, cs in jobs]
        ops = list(pool.map(lambda x: replay.on_operaton(*x), runs))
    eds = replay.on_edge(runs)
    n, bad = collections.Counter(), collections.Counter()
    for (f, low, gen, cases), rs, op, ed in zip(jobs, refs, ops, eds):
        for c, (state, text), *both in zip(cases, rs, op, ed):
            n["cases"] += 1
            if state is None:
                n["stopped by both"] += 1
            else:
                n["objects"] += len(state[0])
                n["made objects"] += sum(x.startswith("«") for x in state[0])
                n["values"] += len(state[1])
                n["codes"] += len(state[2])
                n["links"] += len(state[3])
            for engine, (result, err, _) in zip(("operaton", "edge"), both):
                if err is not None and LIMIT in err + (both[1][1] or "") and state is not None:
                    n["beyond a limit of FEEL, " + engine] += 1
                    continue
                if err is not None and state is not None and f.parent.name in replay.KNOWN:
                    n["stopped by the DMN only, a known difference, " + engine] += 1
                    continue
                if state is None:
                    want = set(re.findall(r"EF-\d+", text))
                    why = None if err is not None and (engine == "operaton" or LIMIT in err or want & set(re.findall(r"EF-\d+", err))) else f"uchar stops with {text.strip()[-300:]}, DMN: {err or 'no error'}"
                elif err is not None:
                    why = "only the DMN stops: " + err[-300:]
                else:
                    *mine, deposits = generated(gen, c, low["manifest"], result)
                    # the interpreter loses what the value of a creation deposits, where RUNTIME-SEMANTICS ch. 5.6 and the Clingo backend keep it
                    lost = deposits - mine[2] - state[2]
                    n["codes of a creation that the interpreter loses, " + engine] += len(lost)
                    mine = (*mine[:2], mine[2] | deposits & state[2], mine[3])
                    why = None if mine == state else "end states: " + "; ".join(f"{k}: uchar {x.get(k) if isinstance(x, dict) else k in x}, DMN {y.get(k) if isinstance(y, dict) else k in y}" for x, y in zip(state, mine)
                                                               for k in sorted(set(x) | set(y), key=str) if (x.get(k) != y.get(k) if isinstance(x, dict) else (k in x) != (k in y)))
                if why:
                    bad[f.parent.name] += 1
                    if bad[f.parent.name] <= 2:
                        print(f"DIFFERENT {f.parent.name} on {engine}: {why[:700]}\n   {json.dumps(c, ensure_ascii=False)[:900 if os.environ.get('FULL') is None else None]}")
    print(f"{len(jobs)} documents; " + ", ".join(f"{v} {k}" for k, v in n.items()) + f"; {sum(bad.values())} different (two engines counted apart)" + (f" in {dict(bad)}" if bad else ""))
    print("not compared: " + ", ".join(f"{v} {k}" for k, v in skipped.items()))
    return bool(bad)


if __name__ == "__main__":
    sys.exit(main())
