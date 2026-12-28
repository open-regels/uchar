#!/usr/bin/env python3
"""Spike: lower a uchar-ir-v1 document to DMN 1.3 for Operaton 2.1.5.

Throwaway prototype of the card operaton-dmn-backend; the design and what it
showed are in spec/proposals/OPERATON-DMN.md. What it cannot express it refuses
by name (Refuse), it never approximates.

    python3 lower.py ir.json > model.dmn

The model takes the `input` of a uchar-case-v0 document as its variables
(`instances`, `parameters`) plus `asOfDate`; the decision `outcome` gives every
derived member, with the rule that decided and its statute annotations.
"""
import json
import re
import sys
from dataclasses import dataclass, field, replace
from fractions import Fraction
from typing import NamedTuple
from xml.sax.saxutils import escape, quoteattr


class Refuse(Exception):
    pass


# Helpers of the generated expressions. FEEL functions cannot cross a decision,
# call themselves or be passed as an argument, so each literal expression
# carries the ones it uses, in this order (a helper sees only earlier ones).
# Numbers are exact: decimals as FEEL numbers, fractions as {n, d} with d > 0.
HELPERS = [
    ("f_nn", 'function(l) if l = null then [] else l'),
    ("f_z", 'function(a) if a = null then 0 else a'),
    ("f_inst", 'function(l) instances[item.label = l][1]'),
    ("f_in", 'function(l, a) get value(f_inst(l).attributes, a)'),
    ("f_is", 'function(l, ts) list contains(ts, f_inst(l).objectType)'),
    ("f_has", 'function(l, k) list contains(f_nn(f_inst(l).characteristics), k)'),
    ("f_tl", 'function(v, f) if v = null then [] else if v.timeline = null then [{a: "", b: "~", w: get value(v, f)}] '
             'else for g in v.timeline return {a: if g.from = null then "" else g.from, b: if g.to = null then "~" else g.to, w: get value(g.value, f)}'),
    ("f_ktl", 'function(l, k) for g in f_nn(get value(f_inst(l).characteristicTimelines, k)) return '
              '{a: if g.from = null then "" else g.from, b: if g.to = null then "~" else g.to, w: true}'),
    ("f_at", 'function(t, p0) t[item.a <= p0 and item.b > p0][1].w'),
    ("f_cuts", 'function(cs) sort(distinct values(concatenate([""], cs))[item != null and item != "~"], function(x, y) x < y)'),
    ("f_r", 'function(a) if a = null then null else {n: a, d: 1}'),
    ("f_rin", 'function(s) if s = null then null else if contains(s, "/") then {n: number(substring before(s, "/")), d: number(substring after(s, "/"))} else {n: number(s), d: 1}'),
    ("f_rz", 'function(a) if a = null then {n: 0, d: 1} else a'),
    ("f_radd", 'function(a, b) if a.d = b.d then {n: a.n + b.n, d: a.d} else {n: a.n * b.d + b.n * a.d, d: a.d * b.d}'),
    ("f_rsub", 'function(a, b) if a.d = b.d then {n: a.n - b.n, d: a.d} else {n: a.n * b.d - b.n * a.d, d: a.d * b.d}'),
    ("f_rmul", 'function(a, b) {n: a.n * b.n, d: a.d * b.d}'),
    ("f_rdiv", 'function(a, b) if a = null then {n: 0, d: 1} else if b = null then null else if b.n = 0 then null '
               'else if b.n < 0 then {n: -(a.n * b.d), d: -(a.d * b.n)} else {n: a.n * b.d, d: a.d * b.n}'),
    ("f_q", 'function(r) if r = null then null else r.n / r.d'),
    ("f_rout", 'function(r) if r = null then null else if decimal(r.n / r.d, 15) * r.d = r.n then string(decimal(r.n / r.d, 15)) else string(r.n) + "/" + string(r.d)'),
    ("f_fit", 'function(r, k) if r = null then null else if decimal(r.n / r.d, k) * r.d = r.n then decimal(r.n / r.d, k) else null'),
    ("f_lt", 'function(a, b) if a = null or b = null then false else a < b'),
    ("f_le", 'function(a, b) if a = null or b = null then false else a <= b'),
    ("f_eqs", 'function(a, b) if a = null or b = null then false else a = b'),
    ("f_rlt", 'function(a, b) if a = null or b = null then false else a.n * b.d < b.n * a.d'),
    ("f_rle", 'function(a, b) if a = null or b = null then false else a.n * b.d <= b.n * a.d'),
    ("f_req", 'function(a, b) if a = null or b = null then (a = null and b = null) else a.n * b.d = b.n * a.d'),
    # dates (ch. 3.8): whole units, the month end clamps, an empty count is 0; whole units between two dates
    ("f_dplus", 'function(s, n, u) if s = null then null else string(date(s) + round down(if n = null then 0 else n, 0) * duration(u))'),
    ("f_pack", 'function(s) (12 * date(s).year + date(s).month - 1) * 32 + date(s).day'),
    ("f_days", 'function(a, b, k) if a = null or b = null then null else round down((date(b) - date(a)).days / k, 0)'),
    ("f_months", 'function(a, b, k) if a = null or b = null then null else round down(round down((f_pack(b) - f_pack(a)) / 32, 0) / k, 0)'),
    ("f_clamp", 'function(x, lo, hi) if x = null then null else if lo != null and x < lo then lo else if hi != null and x > hi then hi else x'),
    ("f_first", 'function(l) if count(l) = 0 then null else sort(l, function(x, y) x < y)[1]'),
    ("f_last", 'function(l) if count(l) = 0 then null else sort(l, function(x, y) x > y)[1]'),
    ("f_sum", 'function(l) if count(l) = 0 then null else sum(l)'),
    # an exact sum of fractions, over the engine's `partial` (the results of the loop so far)
    ("f_rsum", 'function(l) if count(l) = 0 then null else (for i in 1..count(l) return if i = 1 then l[1] else f_radd(partial[-1], l[i]))[-1]'),
    # on a conflict of unordered groups nothing is written: the input stands
    ("f_keep", 'function(g, i) if g.x = null then g else {n: null, s: [], w: i, x: g.x, ch: g.ch}'),
    # merge the periods of a cut set to maximal runs and drop the empty ones
    ("f_starts", 'function(ps) (for i in 1..count(ps) return if i = 1 then 1 else if ps[i].w = ps[i - 1].w then null else i)[item != null]'),
    ("f_runs", 'function(ps, st) (for m in 1..count(st) return {a: ps[st[m]].a, b: if m = count(st) then "~" else ps[st[m + 1]].a, w: ps[st[m]].w})[item.w != null]'),
    # position of a day on the grid, times the common denominator of its period lengths (exact)
    ("f_pday", 'function(s) if s = "" or s = "~" then null else (date(s) - date("0001-01-01")).days'),
    ("f_pmonth", 'function(s) if s = "" or s = "~" then null else (date(s).year * 12 + date(s).month) * 377580 + (date(s).day - 1) * '
                 '(377580 / (date(date(s).year, date(s).month, 1) + duration("P1M") - date(date(s).year, date(s).month, 1)).days)'),
    ("f_pyear", 'function(s) if s = "" or s = "~" then null else date(s).year * 133590 + (date(s) - date(date(s).year, 1, 1)).days * '
                '(133590 / (date(date(s).year + 1, 1, 1) - date(date(s).year, 1, 1)).days)'),
]
GRID = {"day": ("f_pday", 1), "month": ("f_pmonth", 377580), "year": ("f_pyear", 133590)}
FIELDS = {"Number": "number", "Date": "date", "Text": "text", "Enumeration": "enumeration", "Boolean": "boolean"}


def lit(s):
    return json.dumps(s, ensure_ascii=False)


def known(node, *keys):
    extra = set(node) - set(keys) - {"node", "source", "designations", "origin", "type"}
    if extra:
        raise Refuse(f"{node.get('node', 'form')}: {', '.join(sorted(extra))}")


class Val(NamedTuple):
    code: str
    rep: str               # dec, rat, date, text, bool
    unit: tuple = ()       # sorted ((abbreviation, class, factor), exponent), static


def unit_of(dt):
    out = []
    for u in dt.get("unit") or []:
        f = u.get("factorToCanonical") or {"num": 1, "den": 1}
        out.append(((u["abbreviation"], u.get("canonical") or u["abbreviation"], Fraction(f["num"], f["den"])), u.get("exponent", 1)))
    return tuple(sorted(out))


def times(u, v, sign=1):
    """the unit of a product and the constant its value takes (RUNTIME-SEMANTICS ch. 2.6 rule 2)"""
    out, c = dict(u), Fraction(1)
    for b, e in v:
        a = b if b in out else next((x for x in out if x[1] == b[1]), None)
        if a is None:
            out[b] = e * sign
        else:
            c *= (b[2] / a[2]) ** (e * sign)
            out[a] += e * sign
    return tuple(sorted((a, e) for a, e in out.items() if e)), c


def convert(u, v):
    """the constant that restates a value of unit u into unit v"""
    def dim(w):
        d, f = {}, Fraction(1)
        for a, e in w:
            d[a[1]] = d.get(a[1], 0) + e
            f *= a[2] ** e
        return {k: e for k, e in d.items() if e}, f
    (du, fu), (dv, fv) = dim(u), dim(v)
    if du != dv:
        raise Refuse("incompatible units")
    return fu / fv


@dataclass(frozen=True)
class Env:
    form: tuple            # (label expression, object type)
    elem: tuple            # the subject of the position: the form subject, or the member of a fold
    period: str = None     # the first day of the period that is evaluated; None in a scalar form
    binders: dict = field(default_factory=dict)


class Lowering:
    def __init__(self, doc):
        self.doc, m, r = doc, doc["model"], doc["rules"]
        if "inferFromEmpty" in doc:
            raise Refuse("inferFromEmpty")
        for k in ("objectCreations", "allocations", "uniquenesses", "factCreations"):
            if r.get(k):
                raise Refuse(k)
        # a start point is read by the members on its timeline only
        if r.get("startPointDeterminations") and '"timelineName"' in json.dumps(m):
            raise Refuse("startPointDeterminations")
        if any(g.get("recursive") for g in r.get("ruleGroups", [])):
            raise Refuse("recursive rule group")
        self.types = {t["name"]: t for t in m["objectTypes"]}
        self.facts = {f["name"]: f for f in m["factTypes"]}
        self.params = {p["name"]: p for p in m["parameters"]}
        self.n = 0
        self.ids, self.deps, self.decisions = {}, None, []
        self.targets = {}
        for rule in r["rules"]:
            for v in rule["versions"]:
                known(v, "validity", "target", "value", "condition", "kind", "presentation")
                self.window(v["validity"])
                t = v["target"]
                if t["node"] != "AttributeReference" or "path" in t:
                    raise Refuse("target " + t["node"])
                key = self.key(t["subjectType"], t["attribute"], v["kind"] == "characteristic")
                self.targets.setdefault(key, {"rules": [], "groups": []})["rules"].append((t["subjectType"], rule, v))
        for g in r.get("prioritizedDefaults", []):
            known(g, "name", "subject", "characteristic", "attribute", "defaults", "unordered", "validity")
            self.window(g.get("validity") or {})
            key = self.key(g["subject"], g.get("attribute") or g["characteristic"], "characteristic" in g)
            self.targets.setdefault(key, {"rules": [], "groups": []})["groups"].append(g)

    def window(self, v):
        if "from" in v or "to" in v:
            raise Refuse("validity window")

    # ---- the model
    def chain(self, t):
        out = []
        while t:
            out.append(t)
            t = self.types[t].get("supertype")
        return out

    def below(self, t):
        return [x for x in self.types if t in self.chain(x)]

    def member(self, t, name, char):
        """(declaring type, declaration); an attribute and a characteristic may share a name"""
        for d in self.chain(t):
            for x in self.types[d]["characteristics" if char else "attributes"]:
                if x["name"] == name:
                    if "dimensions" in x:
                        raise Refuse("dimension")
                    return d, x
        raise Refuse(f"member {t}.{name} not found")

    def key(self, t, name, char):
        return self.member(t, name, char)[0], name, char

    def rep(self, dt):
        n = dt["node"]
        if n == "Number":
            return "rat" if not dt.get("whole") and not dt.get("decimals") else "dec"
        if n == "Date" and dt.get("precision", "day") == "day":
            return "date"
        if n in ("Text", "Enumeration"):
            return "text"
        if n == "Boolean":
            return "bool"
        raise Refuse("datatype " + n)

    def grid(self, facet):
        if facet.get("count", 1) != 1 or "fixedStart" in facet or "timelineName" in facet:
            raise Refuse("timeline grid with a start point or a count")
        return facet["granularity"]

    def var(self, p):
        self.n += 1
        return f"{p}{self.n}"

    # ---- decisions
    def dec(self, key):
        """the id of the decision of a derived member; notes the dependency"""
        if key not in self.ids:
            self.ids[key] = "d_" + re.sub(r"\W+", "_", f"{len(self.ids) + 1}_{key[0]}_{key[1]}", flags=re.A).strip("_")
        self.deps.add(key)
        return self.ids[key]

    def links(self, fact, role, start):
        """labels of the objects that fill `role` of `fact`, linked to `start` (a label expression)"""
        f = self.facts[fact]
        if f.get("reciprocal") or len(f["roles"]) != 2:
            raise Refuse("reciprocal fact type")
        d = self.dec(("fact", fact))
        near = "q" if f["roles"][0]["name"] == role else "p"
        return f"{d}[item.{near} = {start}].{'p' if near == 'q' else 'q'}"

    def fact_decision(self, fact):
        f, sides = self.facts[fact], []
        for i, far in ((0, 1), (1, 0)):
            holder, role = f["roles"][i], f["roles"][far]
            for g in self.facts.values():
                for j in (0, 1):
                    if g is not f and len(g["roles"]) == 2 and {g["roles"][1 - j]["name"], g["roles"][1 - j].get("plural")} & {role["name"], role.get("plural")} - {None} \
                            and set(self.below(g["roles"][j]["objectType"])) & set(self.below(holder["objectType"])):
                        raise Refuse("role name in two fact types")
            names = [n for n in dict.fromkeys((role["name"], role.get("plural"))) if n]
            reach = "concatenate(" + ", ".join(f"f_nn(get value(o1.roles, {lit(n)}))" for n in names) + ")"
            row = "{p: o1.label, q: t1}" if i == 0 else "{p: t1, q: o1.label}"
            sides.append(f"flatten(for o1 in instances[list contains({self.typelist(holder['objectType'])}, item.objectType)] return for t1 in {reach} return {row})")
        return f"distinct values(concatenate({', '.join(sides)}))"

    def typelist(self, t):
        return "[" + ", ".join(lit(x) for x in self.below(t)) + "]"

    # ---- reads
    def subject(self, node, env):
        if "anchor" in node:
            return env.form
        return env.elem

    def hop(self, b, start):
        roles = {r["name"]: r for r in self.facts[b["factType"]]["roles"]}
        return self.links(b["factType"], b["role"], start), roles[b["role"]]["objectType"]

    def locate(self, node, env):
        """(label expression, declaring type, name, declaration) of an attribute read"""
        known(node, "attribute", "subjectType", "anchor", "path")
        s, t = self.subject(node, env)
        for b in node.get("path", []):
            code, t = self.hop(b, s)
            s = f"{code}[1]"
        if node["subjectType"] not in self.chain(t):
            raise Refuse("read below the type of its subject")
        key = self.key(node["subjectType"], node["attribute"], False)
        return s, key, self.member(*key)[1]

    def timeline(self, s, key, decl):
        if key in self.targets:
            return f"f_nn({self.dec(key)}[item.id = {s}][1].t)"
        return f"f_ktl({s}, {lit(key[1])})" if key[2] else f"f_tl(f_in({s}, {lit(key[1])}), {lit(FIELDS[decl['datatype']['node']])})"

    def raw(self, code, rep):
        return {"dec": f"number({code})", "rat": f"f_rin({code})"}.get(rep, code)

    def read(self, node, env):
        s, key, decl = self.locate(node, env)
        rep, unit = self.rep(decl["datatype"]), unit_of(decl["datatype"])
        if "timeline" in decl:
            if env.period is None:
                raise Refuse("time-dependent value in a scalar slot")
            return Val(self.raw(f"f_at({self.timeline(s, key, decl)}, {env.period})", rep), rep, unit)
        if key in self.targets:
            return Val(self.raw(f"{self.dec(key)}[item.id = {s}][1].w", rep), rep, unit)
        return Val(self.label(self.raw(f"get value(f_in({s}, {lit(key[1])}), {lit(FIELDS[decl['datatype']['node']])})", rep), decl["datatype"]), rep, unit)

    def label(self, code, dt):
        """an enumeration value of the input as its declared label (it ignores case)"""
        if dt["node"] != "Enumeration":
            return code
        self.n += 1
        return f"{json.dumps(dt['values'], ensure_ascii=False)}[lower case(item) = lower case({code})][1]"

    def param(self, node):
        p = self.params[node["parameter"]]
        rep = self.rep(p["datatype"])
        return f"get value(parameters, {lit(p['name'])})", FIELDS[p["datatype"]["node"]], rep, "timeline" in p

    # ---- the cut set: every day on which something the node reads can change
    def cuts(self, node, env, out):
        n = node.get("node")
        if n == "AttributeReference":
            s, key, decl = self.locate(node, env)
            if "timeline" in decl:
                t = self.timeline(s, key, decl)
                out += [f"{t}.a", f"{t}.b"]
        elif n == "CharacteristicCheck":
            s, key, decl, _ = self.check(node, env)
            if "timeline" in decl:
                t = self.timeline(s, key, decl)
                out += [f"{t}.a", f"{t}.b"]
        elif n == "ParameterReference":
            code, f, _, temporal = self.param(node)
            if temporal:
                out += [f"f_tl({code}, {lit(f)}).a", f"f_tl({code}, {lit(f)}).b"]
        elif n == "TimeWindow":
            out += [f"[{c}]" for c in self.bounds(node, env) if c]
        elif n in ("Aggregation", "QuantifierFold"):
            if "sourceRole" in node or "sourcePath" in node:
                e, t, labels = self.members_(node, env)
                inner = []
                for x in node.get("arguments", []) + [node[k] for k in ("filter", "test") if k in node]:
                    self.cuts(x, replace(env, elem=(e, t)), inner)
                if inner:
                    out.append(f"flatten(for {e} in {labels} return concatenate({', '.join(inner)}))")
            else:
                for x in node.get("arguments", []):
                    self.cuts(x, env, out)
            if "emptyFallback" in node:
                self.cuts(node["emptyFallback"], env, out)
        else:
            for k, v in node.items():
                if k in ("type", "source"):
                    continue
                for x in v if isinstance(v, list) else [v]:
                    if isinstance(x, dict) and "node" in x:
                        self.cuts(x, env, out)
        return out

    # ---- values: (FEEL, representation)
    def expr(self, node, env):
        f = getattr(self, "x_" + node["node"], None)
        if not f:
            raise Refuse(node["node"])
        return Val(*f(node, env))

    def scale(self, x, c):
        """a value times a constant"""
        if c == 1:
            return x
        d = c.denominator
        while d % 2 == 0:
            d //= 2
        while d % 5 == 0:
            d //= 5
        v = self.var("v")
        if d == 1 and x.rep == "dec":
            k = format(__import__("decimal").Decimal(c.numerator) / c.denominator, "f")
            return Val(f"(for {v} in [{x.code}] return if {v} = null then null else {v} * {k})[1]", "dec", x.unit)
        return Val(f"(for {v} in [{self.rat(x)}] return if {v} = null then null else f_rmul({v}, {{n: {c.numerator}, d: {c.denominator}}}))[1]", "rat", x.unit)

    def rat(self, x):
        code, rep = x[:2]
        if rep == "rat":
            return code
        if rep == "dec":
            return f"{{n: {code}, d: 1}}" if re.fullmatch(r"-?[\d.]+", code) else f"f_r({code})"
        raise Refuse("arithmetic over " + rep)

    def x_Literal(self, node, env):
        known(node, "value")
        (k, v), = node["value"].items()
        unit = unit_of(node["type"])
        if k == "number":
            if "/" in v:
                a, b = v.split("/")
                return Val(f"{{n: {a}, d: {b}}}", "rat", unit)
            return Val(v, "dec", unit)
        if k == "boolean":
            return str(v).lower(), "bool"
        if k in ("text", "enumeration", "date"):
            return lit(v), "date" if k == "date" else "text"
        raise Refuse("literal " + k)

    def x_AttributeReference(self, node, env):
        return self.read(node, env)

    def x_ParameterReference(self, node, env):
        known(node, "parameter")
        code, f, rep, temporal = self.param(node)
        unit = unit_of(self.params[node["parameter"]]["datatype"])
        if temporal:
            return Val(self.raw(f"f_at(f_tl({code}, {lit(f)}), {env.period or 'asOfDate'})", rep), rep, unit)
        return Val(self.raw(f"get value({code}, {lit(f)})", rep), rep, unit)

    def x_ContextValue(self, node, env):
        known(node, "name")
        if node["name"] == "evaluationDate":
            return "asOfDate", "date"
        if node["name"] == "evaluationYear":
            return "date(asOfDate).year", "dec"
        raise Refuse("context value " + node["name"])

    def x_Binary(self, node, env):
        known(node, "op", "left", "right")
        op, l, r = node["op"], self.expr(node["left"], env), self.expr(node["right"], env)
        if l.rep == "date" and op in ("plus", "minus") and r.rep in ("dec", "rat"):
            fam, k = self.calendar(r.unit)
            n = r.code if r.rep == "dec" else f"f_q({r.code})"
            step = "P" + str(k) + ("D" if fam == "f_days" else "M")
            return f"f_dplus({l.code}, {n if op == 'plus' else f'-1 * f_z({n})'}, {lit(step)})", "date"
        if not {l.rep, r.rep} <= {"dec", "rat"}:
            raise Refuse(f"{op} over {l.rep} and {r.rep}")
        if op == "power":
            raise Refuse("power")
        c = Fraction(1)
        if op in ("plus", "minus", "reducedBy"):
            r, unit = self.scale(r, convert(r.unit, l.unit)), l.unit
        elif op == "percentageOf":
            unit = r.unit
        else:
            unit, c = times(l.unit, r.unit, 1 if op == "times" else -1)
        if op in ("dividedBy", "dividedByAbs"):
            q = self.scale(Val(f"f_rdiv({self.rat(l)}, {self.rat(r)})", "rat"), c).code
            return (q, "rat", unit) if op == "dividedBy" else (f"round down(f_q({q}), 5)", "dec", unit)
        if op == "percentageOf":
            l = Val(f"0.01 * f_z({l.code})", "dec") if l.rep == "dec" else Val(f"f_rmul({{n: 1, d: 100}}, f_rz({l.code}))", "rat")
            op = "times"
        z = lambda x: x.code if re.fullmatch(r"-?[\d.]+", x.code) else f"f_z({x.code})"
        if "rat" in (l.rep, r.rep):
            a, b = self.rat(l), self.rat(r)
            if op == "reducedBy":
                v = self.var("v")
                return f"(for {v} in [{a}] return if {v} = null then null else f_rsub({v}, f_rz({b})))[1]", "rat", unit
            f = {"plus": "f_radd", "minus": "f_rsub", "times": "f_rmul"}[op]
            return self.scale(Val(f"{f}(f_rz({a}), f_rz({b}))", "rat", unit), c)
        if op == "reducedBy":
            return f"({l.code} - {z(r)})", "dec", unit
        return self.scale(Val(f"({z(l)} {dict(plus='+', minus='-', times='*')[op]} {z(r)})", "dec", unit), c)

    def calendar(self, unit):
        """the calendar step of a unit, by its spelling (ch. 3.8)"""
        if len(unit) == 1 and unit[0][1] == 1:
            n = unit[0][0][0].strip().lower()
            for names, step in (("jaar jr jaren", ("f_months", 12)), ("maand mnd maanden", ("f_months", 1)), ("kwartaal kw kwartalen", ("f_months", 3)),
                                ("week wk weken", ("f_days", 7)), ("dag dg dagen", ("f_days", 1))):
                if n in names.split():
                    return step
        raise Refuse("a duration in no calendar unit")

    def x_Rounding(self, node, env):
        known(node, "base", "mode", "decimals")
        x, rep, unit = self.expr(node["base"], env)
        if rep not in ("dec", "rat"):
            raise Refuse("rounding of " + rep)
        f = {"floor": "floor", "ceiling": "ceiling", "halfAwayFromZero": "round half up", "towardZero": "round down", "awayFromZero": "round up"}[node["mode"]]
        return f"{f}({x if rep == 'dec' else f'f_q({x})'}, {node['decimals']})", "dec", unit

    def x_Clamp(self, node, env):
        known(node, "base", "minimum", "maximum")
        xs = [self.expr(node[k], env) if k in node else None for k in ("base", "minimum", "maximum")]
        xs = [self.scale(x, convert(x.unit, xs[0].unit)) if x else Val("null", "dec") for x in xs]
        if {x[1] for x in xs} != {"dec"}:
            raise Refuse("clamp over fractions")
        return f"f_clamp({', '.join(x[0] for x in xs)})", "dec", xs[0].unit

    def x_BuiltinCall(self, node, env):
        known(node, "kind", "arguments")
        xs = [self.expr(a, env) for a in node["arguments"]]
        if node["kind"] in ("yearOf", "monthOf", "dayOf") and xs[0][1] == "date":
            return f"date({xs[0][0]}).{node['kind'][:-2]}", "dec"
        if node["kind"] == "absoluteValue" and xs[0][1] == "dec":
            return f"abs({xs[0][0]})", "dec", xs[0].unit
        if node["kind"] in ("duration", "absoluteDuration"):
            unit = unit_of(node["type"])
            f, k = self.calendar(unit)
            code = f"{f}({xs[0].code}, {xs[1].code}, {k})"
            return code if node["kind"] == "duration" else f"abs({code})", "dec", unit
        raise Refuse("builtin " + node["kind"])

    def x_IfThenElse(self, node, env):
        known(node, "condition", "then", "else")
        a, b = self.expr(node["then"], env), self.expr(node["else"], env)
        unit = a.unit
        b = self.scale(b, convert(b.unit, unit))
        if a[1] != b[1]:
            a, b = (self.rat(a), "rat"), (self.rat(b), "rat")
        return f"(if {self.cond(node['condition'], env)} then {a[0]} else {b[0]})", a[1], unit

    def x_Let(self, node, env):
        known(node, "binder", "value", "body")
        if node["binder"] in env.binders:
            raise Refuse("a binder that shadows another")
        v = self.var("v")
        x = self.expr(node["value"], env)
        inner = replace(env, binders={**env.binders, node["binder"]: Val(v, x.rep, x.unit)})
        body = self.expr(node["body"], inner)
        # reading an empty binder makes the whole Let empty; one that is not read does nothing (ch. 10.6)
        empty = self.reads(node["body"], node["binder"], inner, f"{v} = null")
        return f"(for {v} in [{x.code}] return {f'if {empty} then null else ' if empty else ''}{body.code})[1]", body.rep, body.unit

    def reads(self, node, name, env, hit):
        """where the evaluation of `node` reads the binder: a FEEL condition around `hit`, None if it never does"""
        n = node.get("node")
        if n == "BinderRef":
            return hit if node["name"] == name else None
        sub = lambda x: self.reads(x, name, env, hit)
        either = lambda xs: (lambda ys: None if not ys else ys[0] if len(ys) == 1 else "(" + " or ".join(ys) + ")")([y for y in xs if y])
        if n == "IfThenElse":
            a, b, c = sub(node["condition"]), sub(node["then"]), sub(node["else"])
            branch = f"(if {self.cond(node['condition'], env)} then {b or 'false'} else {c or 'false'})" if b or c else None
            return either([a, branch])
        if n in ("Binary", "Rounding", "Clamp", "Comparison", "BuiltinCall"):
            if n == "Binary" and node["op"].startswith("divided") and sub(node["right"]):
                raise Refuse("a binder in a divisor")
            return either([sub(x) for k in ("left", "right", "base", "minimum", "maximum") if k in node for x in [node[k]]] + [sub(x) for x in node.get("arguments", [])])
        if any(self.mentions(v, name) for v in node.values()):
            raise Refuse("a binder read inside " + str(n))
        return None

    def mentions(self, o, name):
        if isinstance(o, dict):
            return (o.get("node") == "BinderRef" and o["name"] == name) or any(self.mentions(v, name) for v in o.values())
        return isinstance(o, list) and any(self.mentions(v, name) for v in o)

    def x_BinderRef(self, node, env):
        known(node, "name")
        if node["name"] not in env.binders:
            raise Refuse("binder")
        return env.binders[node["name"]]

    def members_(self, node, env):
        """(element variable, element type, FEEL list of labels) of the range of a fold, before its filter"""
        start = env.elem[0] if "anchor" not in node else env.form[0]
        steps = [node["sourceRole"]] if "sourceRole" in node else node["sourcePath"]
        code, t = self.hop(steps[0], start)
        for b in steps[1:]:  # the flat union: an object counts once (ch. 3.4b)
            e = self.var("e")
            nxt, t = self.hop(b, e)
            code = f"distinct values(flatten(for {e} in {code} return {nxt}))"
        el = node.get("elementType", t)
        if el != t:
            if t in self.chain(el):
                code = f"{code}[f_is(item, {self.typelist(el)})]"
            elif el not in self.chain(t):
                raise Refuse("element type beside its role")
        return self.var("e"), el if t in self.chain(el) else t, code

    def x_Aggregation(self, node, env):
        known(node, "kind", "arguments", "elementType", "anchor", "filter", "emptyFallback", "sourceRole", "sourcePath")
        kind, args = node["kind"], node["arguments"]
        if "sourceRole" in node or "sourcePath" in node:
            e, t, labels = self.members_(node, env)
            inner = replace(env, elem=(e, t))
            if "filter" in node:
                labels = f"(for {e} in {labels} return if {self.cond(node['filter'], inner)} then {e} else null)[item != null]"
            if kind == "count":
                if "sourcePath" in node:
                    raise Refuse("count over a path")
                return f"count({labels})", "dec"
            x, rep, unit = self.expr(args[0], inner)
            vals = f"(for {e} in {labels} return {x})[item != null]"
        else:
            if kind == "total" and env.period is None and len(args) == 1:
                return self.total(node, env)
            if len(args) < 2 or kind in ("count", "total", "sum", "filledCount") or "filter" in node:
                raise Refuse(f"{kind} without a role")
            xs = [self.expr(a, env) for a in args]
            rep = xs[0][1]
            unit = xs[0].unit
            xs = [self.scale(x, convert(x.unit, unit)) for x in xs]
            if len({x[1] for x in xs}) > 1:
                raise Refuse("listed fold over mixed values")
            vals = f"[{', '.join(x[0] for x in xs)}][item != null]"
        if kind == "filledCount":
            return f"count({vals})", "dec"
        if kind in ("sum", "total"):
            code = f"{'f_sum' if rep == 'dec' else 'f_rsum'}({vals})"
            if kind == "total":
                return f"{'f_z' if rep == 'dec' else 'f_rz'}({code})", rep, unit
            if "emptyFallback" in node:
                if rep != "dec":
                    raise Refuse("a fallback for a sum over fractions")
                fb = self.expr(node["emptyFallback"], env)
                fb = self.scale(fb, convert(fb.unit, unit)) if fb.unit or fb.code.strip("0.") else fb
                if fb[1] != "dec":
                    raise Refuse("fractional fallback")
                v = self.var("v")
                return f"(for {v} in [{code}] return if {v} = null then {fb[0]} else {v})[1]", "dec", unit
            return code, rep, unit
        if rep not in ("dec", "date"):
            raise Refuse(f"{kind} over {rep}")
        return f"{'f_first' if kind in ('minimum', 'first') else 'f_last'}({vals})", rep, unit

    def total(self, node, env):
        """the temporal total (RUNTIME-SEMANTICS ch. 3.6): value times length per period of the cut set"""
        arg, cond = node["arguments"][0], node.get("filter")
        if arg["node"] != "AttributeReference":
            raise Refuse("total over a compound value")
        _, key, decl = self.locate(arg, env)
        if "timeline" not in decl:
            raise Refuse("total of a scalar")
        if key not in self.targets and cond is None:
            raise Refuse("own total of an input timeline")
        g = self.grid(decl["timeline"])
        if g not in GRID:
            raise Refuse("total on a grid of " + g)
        f, den = GRID[g]
        unit = dict(unit_of(decl["datatype"]))
        if unit:  # ch. 2.6 rule 8: the negative factor of the grid's own unit rises one power
            own = next((a for a, e in unit.items() if e < 0 and a[0] == {"day": "dg", "month": "mnd", "year": "jr"}[g]), None)
            if not own:
                raise Refuse("total of a unit without its grid unit")
            unit[own] += 1
        unit = tuple(sorted((a, e) for a, e in unit.items() if e))
        k, cs = self.var("k"), self.var("cs")
        p = f"{cs}[{k}]"
        penv = replace(env, period=p)
        rat = self.rep(decl["datatype"]) == "rat"
        value = f"{'f_rz' if rat else 'f_z'}({self.expr(arg, penv).code})"
        zero = "{n: 0, d: 1}" if rat else "0"
        if cond is not None:
            value = f"(if {self.cond(cond, penv)} then {value} else {zero})"
        cut = f"f_cuts(concatenate({', '.join(self.cuts(arg, env, []) + (self.cuts(cond, env, []) if cond else []))}))"
        # an open period with a value other than 0 has no length: the total becomes null (EF-036)
        v = self.var("v")
        length = f"({f}(if {k} = count({cs}) then \"~\" else {cs}[{k} + 1]) - {f}({p}))"
        part = f"(if {v}.n = 0 then {zero} else {{n: {v}.n * {length}, d: {v}.d}})" if rat else f"(if {v} = 0 then 0 else {v} * {length})"
        code = f"(for {cs} in [{cut}] return {'f_rsum' if rat else 'sum'}(for {k} in 1..count({cs}) return (for {v} in [{value}] return {part})[1]))[1]"
        if rat:
            return self.scale(Val(code, "rat", unit), Fraction(1, den))
        return (code, "dec", unit) if den == 1 else (f"{{n: {code}, d: {den}}}", "rat", unit)

    # ---- conditions: always true or false, never null
    def cond(self, node, env):
        if "wholePeriod" in node:
            raise Refuse("WholePeriod")
        if self.divides(node):
            raise Refuse("division inside a condition")
        f = getattr(self, "c_" + node["node"], None)
        if not f:
            raise Refuse(node["node"])
        return f(node, env)

    def quantify(self, q, n, parts):
        if q in ("all", "the"):
            return "(" + " and ".join(parts) + ")" if parts else "true"
        if q == "none":
            return "not(" + " or ".join(parts) + ")" if parts else "true"
        return f"(count([{', '.join(parts)}][item = true]) {dict(atLeast='>=', atMost='<=', exactly='=')[q]} {n})"

    def c_Compound(self, node, env):
        known(node, "quantifier", "threshold", "parts")
        return self.quantify(node["quantifier"], node["threshold"], [self.cond(p, env) for p in node["parts"]])

    def c_Comparison(self, node, env):
        known(node, "op", "left", "right")
        l, r, op = self.expr(node["left"], env), self.expr(node["right"], env), node["op"]
        op = {"earlier": "less", "earlierOrEqual": "lessOrEqual", "later": "greater", "laterOrEqual": "greaterOrEqual"}.get(op, op)
        num = {l[1], r[1]} <= {"dec", "rat"}
        if not num and l[1] != r[1]:
            raise Refuse(f"comparison of {l[1]} and {r[1]}")
        r = self.scale(r, convert(r.unit, l.unit))
        rat = "rat" in (l[1], r[1])
        a, b = (self.rat(l), self.rat(r)) if rat else (l[0], r[0])
        if op in ("equal", "notEqual"):
            same = f"f_req({a}, {b})" if rat else f"({a} = {b})"
            if op == "notEqual":
                return f"not({same})"
            return same if num else f"f_eqs({a}, {b})"
        if op.startswith("greater"):
            a, b = b, a
        return f"{'f_r' if rat else 'f_'}{'le' if op.endswith('OrEqual') else 'lt'}({a}, {b})"

    def c_Predicate(self, node, env):
        known(node, "kind", "operand", "negated", "digits")
        if node["kind"] not in ("empty", "filled"):
            raise Refuse("predicate " + node["kind"])
        x = self.expr(node["operand"], env)[0]
        return f"({x} {'=' if (node['kind'] == 'empty') != node['negated'] else '!='} null)"

    def check(self, node, env):
        known(node, "characteristic", "negated", "host", "anchor", "navigation")
        s, t = self.subject(node, env)
        nav = "navigation" in node
        if nav:
            code, t = self.hop(node["navigation"], s)
            s = f"{code}[1]"
        host, narrow = node.get("host", t), None
        if host not in self.chain(t):
            if t not in self.chain(host):
                raise Refuse("host beside the subject")
            narrow = f"f_is({s}, {self.typelist(host)})"
        key = self.key(host, node["characteristic"], True)
        return s, key, self.member(*key)[1], (nav, narrow)

    def c_CharacteristicCheck(self, node, env):
        s, key, decl, (nav, narrow) = self.check(node, env)
        if "timeline" in decl:
            if env.period is None:
                raise Refuse("time-dependent characteristic in a scalar form")
            code = f"(f_at({self.timeline(s, key, decl)}, {env.period}) = true)"
        elif key in self.targets:
            code = f"({self.dec(key)}[item.id = {s}][1].w = true)"
        else:
            code = f"(f_has({s}, {lit(key[1])}) = true)"
        if narrow:
            code = f"({narrow} = true and {code})"
        if node["negated"]:
            code = f"not({code})"
            if nav:  # an absent link is false, negated or not
                code = f"({s} != null and {code})"
        return code

    def c_RoleMembership(self, node, env):
        known(node, "factType", "role", "negated", "counterpartType")
        other = next(r for r in self.facts[node["factType"]]["roles"] if r["name"] != node["role"])
        code = self.links(node["factType"], other["name"], env.elem[0])
        if "counterpartType" in node:
            code = f"{code}[f_is(item, {self.typelist(node['counterpartType'])})]"
        return f"(count({code}) {'=' if node['negated'] else '>'} 0)"

    def c_QuantifierFold(self, node, env):
        known(node, "quantifier", "threshold", "elementType", "anchor", "filter", "test", "sourceRole", "sourcePath")
        if "sourceRole" not in node and "sourcePath" not in node:
            raise Refuse("quantifier without a role")
        e, t, labels = self.members_(node, env)
        inner = replace(env, elem=(e, t))
        if "filter" in node:
            labels = f"(for {e} in {labels} return if {self.cond(node['filter'], inner)} then {e} else null)[item != null]"
        tests = f"(for {e} in {labels} return {self.cond(node['test'], inner)})"
        q = node["quantifier"]
        if q in ("all", "none"):
            return f"(count({tests}[item = {'false' if q == 'all' else 'true'}]) = 0)"
        return f"(count({tests}[item = true]) {dict(atLeast='>=', atMost='<=', exactly='=')[q]} {node['threshold']})"

    def bounds(self, node, env):
        known(node, "from", "to", "toInclusive")
        out = []
        for k in ("from", "to"):
            if k not in node:
                out.append(None)
                continue
            x, rep = self.expr(node[k], env)[:2]
            if rep != "date":
                raise Refuse("window bound")
            out.append(f'string(date({x}) + duration("P1D"))' if k == "to" and node["toInclusive"] else x)
        return out

    def c_TimeWindow(self, node, env):
        d, (a, b) = env.period or "asOfDate", self.bounds(node, env)
        return "(" + " and ".join(([f"f_le({a}, {d})"] if a else []) + ([f"f_lt({d}, {b})"] if b else [])) + ")"

    # ---- the §9.5 channel: the codes a value deposits, as a second expression beside the value
    def divides(self, node):
        if isinstance(node, dict):
            return node.get("op") in ("dividedBy", "dividedByAbs") or any(self.divides(v) for v in node.values())
        return isinstance(node, list) and any(self.divides(v) for v in node)

    def deposit(self, node, env):
        if not self.divides(node):
            return "[]"
        n = node["node"]
        if n == "Binary":
            l, r = self.deposit(node["left"], env), self.deposit(node["right"], env)
            if node["op"] in ("dividedBy", "dividedByAbs"):
                left, right = self.expr(node["left"], env)[0], self.rat(self.expr(node["right"], env))
                v = self.var("v")
                r = (f"(if {left} = null then [] else concatenate({r}, flatten(for {v} in [{right}] return "
                     f'if {v} = null then ["EF-031"] else if {v}.n = 0 then ["EF-005"] else [])))')
            return f"concatenate({l}, {r})"
        if n == "Rounding":
            return self.deposit(node["base"], env)
        if n == "Let":
            v, x = self.var("v"), self.expr(node["value"], env)
            inner = replace(env, binders={**env.binders, node["binder"]: Val(v, x.rep, x.unit)})
            read = self.reads(node["body"], node["binder"], inner, "true")
            first = f"(if {read} then {self.deposit(node['value'], env)} else [])" if read else "[]"
            return f"flatten(for {v} in [{x.code}] return concatenate({first}, if {v} = null then [] else {self.deposit(node['body'], inner)}))"
        if n == "IfThenElse":
            return f"(if {self.cond(node['condition'], env)} then {self.deposit(node['then'], env)} else {self.deposit(node['else'], env)})"
        raise Refuse("division inside " + n)

    # ---- targets
    def fits(self, x, dt):
        """the assignment gate (ch. 2.4): the value in the representation of its target"""
        x = self.scale(x, convert(x.unit, unit_of(dt)))
        code, rep = x[:2]
        to = self.rep(dt)
        if to == "rat":
            return self.rat(x), False
        if to != rep and {to, rep} != {"dec", "rat"}:
            raise Refuse(f"{rep} written to {to}")
        if to == "dec":
            return (f"f_fit({self.rat(x)}, {0 if dt.get('whole') else dt['decimals']})", True)
        return code, False

    def candidate(self, name, statutes, cond, value, env, decl, char):
        """one writer: j justified, w value, x the exact value where it can miss the declared decimals"""
        j = self.cond(cond, env) if cond else "true"
        parts = [f"n: {lit(name)}", f"s: {json.dumps(statutes or [], ensure_ascii=False)}", f"j: {j}"]
        if char:
            parts.append(f"w: {str(value).lower()}, ch: []")
        else:
            x = self.expr(value, env)
            code, gate = self.fits(x, decl["datatype"])
            if gate:
                parts.append(f"u: {x[0]} != null")
            parts.append(f"w: {code}")
            parts.append(f"ch: {self.deposit(value, env)}")
        return "{" + ", ".join(parts) + "}"

    DECIDED = "[item.j = true and (item.w != null or item.u = true or item.x != null)]"

    def default(self, d, env, decl, char, path):
        known(d, "name", "decision", "justification", "consequence", "initialisation", "exceptions", "statuteAnnotations")
        own = None
        if "decision" in d or "consequence" in d:
            own = self.candidate(d.get("name", ""), d.get("statuteAnnotations"), d.get("justification"), d["decision"] if char else d["consequence"], env, decl, char)
        if "exceptions" not in d:
            return own
        ms = [f"[{', '.join(self.default(x, env, decl, char, f'{path}/{i}') for i, x in enumerate(m['defaults']))}]{self.DECIDED}[1]"
              for m in d["exceptions"]["members"]]
        return self.reconcile(ms, own or "null", path)

    def reconcile(self, members, otherwise, path):
        """declared-unordered members: agree, or conflict on a path-keyed channel fact (ch. 7.2, 7.9)"""
        v = self.var("v")
        return (f"(for {v} in [[{', '.join(members)}]{self.DECIDED}] return if count({v}) = 0 then {otherwise} "
                f"else if count({v}[item.x != null]) > 0 then {v}[item.x != null][1] else if count(distinct values({v}.w)) > 1 "
                f"then {{n: {lit(path)}, s: [], j: true, w: null, x: {lit(path)}, ch: [{lit("EF-027")}]}} else {v}[1])[1]")

    def stack(self, t, key, info):
        """the effective stack of one concrete type (ch. 7.8, 7.10): unordered groups, or one ordered list of (level, default)"""
        levels = list(reversed(self.chain(t)))
        groups = [g for g in info["groups"] if g["subject"] in levels]
        rules = [(l, r, v) for l, r, v in info["rules"] if l in levels]
        if not groups:
            return None, rules
        if len(groups) > 1 and len({g["subject"] for g in groups}) == 1 and not rules:
            return ("unordered", groups), []
        exc, base, init = [], None, None
        for lv in levels:
            own = [d for g in groups if g["subject"] == lv for d in g["defaults"]]
            if len([g for g in groups if g["subject"] == lv]) > 1:
                raise Refuse("unordered groups in a type chain")
            for l, r, v in rules:
                if l == lv:
                    if own:
                        raise Refuse("rule beside a defaults group")
                    own.append({"node": "Default", "name": r["name"], "statuteAnnotations": r.get("statuteAnnotations"),
                                **({"justification": v["condition"]} if "condition" in v else {}),
                                **({"decision": v["value"]["value"]["boolean"]} if v["kind"] == "characteristic" else {"consequence": v["value"]}),
                                **({"initialisation": True} if v["kind"] == "initialisation" else {})})
            own = [{**d, "name": d.get("name") or next((g["name"] for g in groups if g["subject"] == lv), "")} for d in own]
            inits = [d for d in own if d.get("initialisation")]
            own = [d for d in own if not d.get("initialisation")]
            if inits:
                init = (lv, inits[0])
            if own and ("consequence" in own[-1] or "decision" in own[-1]):
                if base and "exceptions" in base[1]:
                    raise Refuse("inherited base with exceptions")
                base = (lv, own.pop())
            exc = [(lv, d) for d in own] + exc
        return ("ordered", exc + ([base] if base else []), init), []

    def target_decision(self, key):
        info = self.targets[key]
        d, name, char = key
        decl = self.member(*key)[1]
        temporal = "timeline" in decl
        if temporal:
            self.grid(decl["timeline"])
        branches = []
        for t in self.below(d):
            s = self.var("s")
            p = self.var("p") if temporal else None
            env = Env((s, t), (s, t), p)
            stack, rules = self.stack(t, key, info)
            nodes, init = [], None
            at = lambda lv: replace(env, form=(s, lv), elem=(s, lv))
            if stack and stack[0] == "unordered":
                known_groups = []
                for i, g in enumerate(stack[1]):
                    ds = [x for x in g["defaults"] if not x.get("initialisation")]
                    if len(ds) != len(g["defaults"]):
                        raise Refuse("initialisation in an unordered group")
                    nodes += [(at(g["subject"]), x) for x in ds]
                    known_groups.append(f"[{', '.join(self.default({**x, 'name': x.get('name') or g['name']}, at(g['subject']), decl, char, f'{d}.{name}/{i}') for i, x in enumerate(ds))}]{self.DECIDED}[1]")
                pick = f"[{self.reconcile(known_groups, 'null', f'{d}.{name}')}]{self.DECIDED}"
            elif stack:
                nodes = [(at(lv), x) for lv, x in stack[1]]
                pick = f"[{', '.join(self.default(x, e, decl, char, f'{d}.{name}/{i}') for i, (e, x) in enumerate(nodes))}]{self.DECIDED}"
                init = stack[2] and (at(stack[2][0]), stack[2][1])
            else:
                cs = []
                for lv, r, v in rules:
                    known(r, "name", "versions", "statuteAnnotations")
                    if v["kind"] == "initialisation":
                        if init:
                            raise Refuse("two initialisations")
                        init = (at(lv), {"name": r["name"], "statuteAnnotations": r.get("statuteAnnotations"), "consequence": v["value"], "justification": v.get("condition")})
                        continue
                    if char and v["value"].get("value") != {"boolean": True}:
                        raise Refuse("characteristic value")
                    nodes.append((at(lv), v))
                    cs.append(self.candidate(r["name"], r.get("statuteAnnotations"), v.get("condition"), True if char else v["value"], at(lv), decl, char))
                pick = f"[{', '.join(cs)}]"
            rep = "bool" if char else self.rep(decl["datatype"])
            if temporal:
                own = f"f_ktl({s}, {lit(name)})" if char else f"f_tl(f_in({s}, {lit(name)}), {lit(FIELDS[decl['datatype']['node']])})"
                inp = f"f_at({own}, {p})" if char else self.raw(f"f_at({own}, {p})", rep)
            else:
                inp = f"(if f_has({s}, {lit(name)}) = true then true else null)" if char else self.label(self.raw(f"get value(f_in({s}, {lit(name)}), {lit(FIELDS[decl['datatype']['node']])})", rep), decl["datatype"])
            entries = [f"cs: {pick}", f"c: cs{self.DECIDED}", f"i: {inp}"]
            if init:
                e, x = init
                entries.append(f"z: {self.candidate(x.get('name', ''), x.get('statuteAnnotations'), x.get('justification'), x['consequence'], e, decl, char)}")
                nodes.append((e, {k: v for k, v in x.items() if v and k in ("consequence", "justification")}))
                entries.append("g: if count(c) > 0 then f_keep(c[1], i) else if i != null then {n: null, s: [], w: i} else if z.j = true and (z.w != null or z.u = true) then z else {n: null, s: [], w: null, ch: if z.j = true then z.ch else []}")
            else:
                entries.append("g: if count(c) > 0 then f_keep(c[1], i) else {n: null, s: [], w: i}")
            w = "(i = true or g.w = true)" if char else "g.w"
            if rep in ("dec", "rat") and not char:
                w = f"f_rout({w})" if rep == "rat" else f"(if {w} = null then null else string({w}))"
            if char and temporal:
                w = f"(if {w} then true else null)"
            # faults: EF-016 two writers that differ, EF-006 a value that does not fit
            fault = 'if g.u = true and g.w = null then "EF-006" else null'
            if not stack and len(rules) > 1:
                fault = f'if count(distinct values(c.w)) > 1 then "EF-016" else {fault}'
            # outside a defaults group every justified writer deposits, inside only the one that decides
            ch = "f_nn(g.ch)" if stack else "distinct values(concatenate(flatten(cs[item.j = true].ch), f_nn(g.ch)))"
            entries += [f"w: {w}", f"x: g.x", f"ch: {ch}", f"f: {fault}", "r: g.n", "s: f_nn(g.s)"]
            objs = f"instances[item.objectType = {lit(t)}].label"
            if not temporal:
                branches.append(f"for {s} in {objs} return {{o: {{{', '.join(entries)}}}, id: {s}, w: o.w, x: o.x, ch: o.ch, f: o.f, r: o.r, s: o.s}}")
                continue
            cut = [f"{own}.a", f"{own}.b"]
            for e, x in nodes:
                for k in ("value", "condition", "consequence", "justification"):
                    if x.get(k):
                        self.cuts(x[k], replace(e, period=None), cut)
                if x.get("exceptions"):
                    self.cuts_default(x, e, cut)
            k = self.var("k")
            body = f"{{o: {{{', '.join(entries)}}}, a: {p}, w: o.w, x: o.x, ch: o.ch, f: o.f, r: o.r, s: o.s}}"
            branches.append(
                f"for {s} in {objs} return {{ps: for {p} in f_cuts(concatenate({', '.join(cut)})) return {body}, id: {s}, "
                f"t: f_runs(ps, f_starts(ps)), x: ps[item.x != null][1].x, ch: distinct values(flatten(ps.ch)), f: ps[item.f != null][1].f, "
                f"why: for {k} in ps return {{from: {k}.a, r: {k}.r, s: {k}.s}}}}")
        return branches[0] if len(branches) == 1 else "concatenate(" + ", ".join(f"({b})" for b in branches) + ")"

    def cuts_default(self, d, env, out):
        for m in d["exceptions"]["members"]:
            for x in m["defaults"]:
                for k in ("consequence", "justification"):
                    if x.get(k):
                        self.cuts(x[k], replace(env, period=None), out)
                if x.get("exceptions"):
                    self.cuts_default(x, env, out)

    def consistency(self, c):
        rows = []
        for v in c["versions"]:
            known(v, "subject", "assertion", "validity")
            self.window(v["validity"])
            s = self.var("s")
            test = self.cond(v["assertion"], Env((s, v["subject"]), (s, v["subject"])))
            rows.append(f"(for {s} in instances[list contains({self.typelist(v['subject'])}, item.objectType)].label return "
                        f"if {test} then null else {{rule: {lit(c['name'])}, id: {s}, ch: {lit("EF-025")}}})[item != null]")
        return rows[0] if len(rows) == 1 else f"concatenate({', '.join(rows)})"

    # ---- the document
    def prelude(self, body):
        need, todo = set(), [body]
        while todo:
            for h, code in HELPERS:
                if h not in need and any(re.search(rf"\b{h}\(", x) for x in todo[-1:]):
                    need.add(h)
                    todo.append(code)
                    break
            else:
                todo.pop()
        head = "".join(f"  {h}: {c},\n" for h, c in HELPERS if h in need)
        return f"{{\n{head}  result: {body}\n}}.result" if head else body

    def lower(self):
        out, done, active = [], set(), []

        def visit(key):
            if key in done:
                return
            if key in active:
                raise Refuse("cyclic dependency")
            active.append(key)
            self.deps = set()
            if key[0] == "fact":
                body, name, extra = self.fact_decision(key[1]), key[1], []
            elif key[0] == "consistency":
                form = self.doc["rules"]["consistencies"][key[1]]
                body, name, extra = self.consistency(form), form["name"], [form]
            else:
                body, name = self.target_decision(key), f"{key[1]} ({key[0]})"
                extra = [r for _, r, _ in self.targets[key]["rules"]] + self.targets[key]["groups"]
            deps = self.deps - {key}
            if key in self.deps:
                raise Refuse("a target that reads itself")
            for d in sorted(deps, key=str):
                visit(d)
            active.pop()
            done.add(key)
            self.deps = set()
            out.append((self.dec(key), name, [self.ids[d] for d in sorted(deps, key=str)], self.prelude(body), extra))

        for k in list(self.targets):
            visit(k)
        for i, _ in enumerate(self.doc["rules"]["consistencies"]):
            visit(("consistency", i))
        ids = [o[0] for o in out if not any(self.ids.get(("fact", f)) == o[0] for f in self.facts)]
        out.append(("outcome", "outcome", ids, "{" + ", ".join(f"{i}: {i}" for i in ids) + "}", []))
        return out

    def dmn(self):
        ds = self.lower()
        x = ['<?xml version="1.0" encoding="UTF-8"?>\n<definitions xmlns="https://www.omg.org/spec/DMN/20191111/MODEL/" xmlns:camunda="http://camunda.org/schema/1.0/dmn" '
             'xmlns:uchar="https://uchar.dev/trace" id="definitions" name="uchar" namespace="https://uchar.dev/dmn">\n']
        for id_, name, req, body, forms in ds:
            x.append(f'<decision id="{id_}" name={quoteattr(name)} camunda:historyTimeToLive="1">\n')
            if forms:
                x.append("  <extensionElements>\n")
                for f in forms:
                    x += self.trace(f)
                x.append("  </extensionElements>\n")
            x.append(f'  <variable id="v_{id_}" name="{id_}"/>\n')
            x += [f'  <informationRequirement id="r_{id_}_{i}"><requiredDecision href="#{r}"/></informationRequirement>\n' for i, r in enumerate(req)]
            x.append(f'  <literalExpression id="l_{id_}" expressionLanguage="feel"><text>{escape(body)}</text></literalExpression>\n</decision>\n')
        return "".join(x) + "</definitions>\n"

    def trace(self, form):
        """where a decision comes from: the rule, its source line and text, its statute annotations"""
        out = []

        def one(name, node):
            src = node.get("source") or {}
            out.append(f"    <uchar:rule name={quoteattr(name)}" + (f' line="{src["line"]}"' if "line" in src else "") + ">")
            if src.get("snippet"):
                out.append(f"<uchar:source>{escape(src['snippet'])}</uchar:source>")
            out.extend(f"<uchar:statute>{escape(a)}</uchar:statute>" for a in node.get("statuteAnnotations") or [])
            out.append("</uchar:rule>\n")

        def nested(d, name):
            one(d.get("name") or name, d)
            for m in d.get("exceptions", {}).get("members", []):
                for y in m["defaults"]:
                    nested(y, name)
        if form["node"] == "PrioritizedDefaults":
            for d in form["defaults"]:
                nested(d, form["name"])
        else:
            t = form["versions"][0].get("target") or {}
            one(form["name"], {"source": form["versions"][0].get("source") or t.get("source"), "statuteAnnotations": form.get("statuteAnnotations")})
        return out

    def result_keys(self):
        """for the runner: decision id -> what it decides"""
        return {self.ids[k]: k for k in self.ids}


if __name__ == "__main__":
    try:
        sys.stdout.write(Lowering(json.load(open(sys.argv[1]))).dmn())
    except Refuse as e:
        sys.exit(f"REFUSED: {e}")
