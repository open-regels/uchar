package dev.uchar.operatondmn;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The FEEL helpers of the generated expressions. A FEEL function cannot cross a decision, call itself or be passed as
 * an argument, so each literal expression carries the ones it uses, in this order: a helper sees only earlier ones.
 *
 * <p>Numbers are exact: a decimal is a FEEL number, a fraction is {n, d} with d above 0. FEEL rounds a result to 34
 * digits without a word, so every product and sum goes through {@code f_x}, which stops the evaluation when a result
 * may have reached them. An {@code assert} that fails raises an error on Operaton and on the edge-rule-engine.
 */
final class Helpers {
    /** the message of a computation beyond the digits of FEEL */
    static final String DIGITS = "DMN-LIMIT a number beyond 34 digits";

    private static final String[][] ALL = {
        {"f_keys", "function(c) if c = null then [] else get entries(c).key"},
        {"f_nums", "function(v) if v = null then [] else if v.cells != null then v.cells.value.number[item != null] else if v.timeline = null then [v.number][item != null] else v.timeline.value.number"},
        {"f_vals", "function(v) if v = null then [] else if v.cells != null then v.cells.value else if v.timeline != null then v.timeline.value else [v]"},
        {"f_nn", "function(l) if l = null then [] else l"},
        {"f_z", "function(a) if a = null then 0 else a"},
        {"f_x", "function(v) if v = null then null else if string length(string(v)) < 34 then v else assert(v, false, \"" + DIGITS + "\")"},
        // the evaluation date and a parameter, which a case that does not give them cannot read (EF-011, EF-014)
        {"f_today", "function(u) if asOfDate = null then assert(null, false, \"EF-011 no evaluation date\") else asOfDate"},
        {"f_win", "function(a, b) if asOfDate = null then assert(false, false, \"EF-012 a validity window without an evaluation date\") else a <= asOfDate and (b = \"~\" or asOfDate <= b)"},
        {"f_par", "function(n) if get value(given.parameters, n) = null then assert(null, false, \"EF-014 \" + n) else get value(given.parameters, n)"},
        // names of the input in the spelling of the declarations `ns`; one that is not declared stays as it is
        {"f_name", "function(s) lower case(string join(split(s, \"[ \\t]+\")[item != \"\"], \" \"))"},
        // the value of a name in a record of the input, its name folded as `n` is
        {"f_field", "function(c, n) get entries(c)[f_name(key) = n][1].value"},
        {"f_same", "function(l, m) count(l) = count(m) and count(l[not(list contains(m, item))]) = 0 and count(m[not(list contains(l, item))]) = 0"},
        // a number inside a list or a record of the input
        {"f_flawn", "function(n, k, p) if n = null or number(n) = null then [\"DMN-INPUT not a number: \" + p] else if k != null and decimal(number(n), k) != number(n) then [\"EF-004 \" + p + \" \" + n] else []"},
        {"f_known", "function(ks, ns) count(ks[not(list contains(ns, item))]) = 0"},
        {"f_spell", "function(k, ns) if list contains(ns, k) then k else (for f in [f_name(k)] return for d in [ns[f_name(item) = f][1]] return if d = null then k else d)[1][1]"},
        {"f_respell", "function(c, ns) if c = null or f_known(f_keys(c), ns) then c else (for es in [for e in get entries(c) return {key: f_spell(e.key, ns), value: e.value}] return if count(distinct values(es.key)) < count(es) then assert(null, false, \"DMN-INPUT a name given twice\") else context(es))[1]"},
        // the objects by their label: those of the input and those that the creations named in `wrap` make
        {"f_all", "given.instances"},
        // the objects that a member is decided for; along a chain those of one depth
        {"f_own", "f_all"},
        {"f_ix", "context(for x in f_all return {key: x.label, value: x})"},
        {"f_inst", "function(l) get value(f_ix, l)"},
        {"f_in", "function(l, a) get value(f_inst(l).attributes, a)"},
        // a cell: a creation writes it under its own name k, the input has it in the list of its attribute
        {"f_cell", "function(l, k, a, ls) if f_in(l, k) != null then f_in(l, k) else f_nn(f_in(l, a).cells)[item.labels = ls][1].value"},
        {"f_is", "function(l, ts) list contains(ts, f_inst(l).objectType)"},
        {"f_has", "function(l, k) list contains(f_nn(f_inst(l).characteristics), k)"},
        // the links {p, q} per object on either side, added to those that stood; a link that is laid twice is one link
        {"f_before", "{p: context([]), q: context([])}"},
        {"f_index", "function(old, links) (for new in [links[not(list contains(f_nn(get value(old.p, item.p)), item.q))]] return {p: context merge([old.p, context(for l in distinct values(new.p) return {key: l, value: distinct values(concatenate(f_nn(get value(old.p, l)), new[item.p = l].q))})]), "
                + "q: context merge([old.q, context(for l in distinct values(new.q) return {key: l, value: distinct values(concatenate(f_nn(get value(old.q, l)), new[item.q = l].p))})])})[1]"},
        // what a round of a recursive group adds to what stands: objects by their label, links by their ends; and how many of the creations `cs` made an object one after the other
        {"f_more", "function(old, new, objects) concatenate(old, if objects then new[not(list contains(old.label, item.label))] else (for ks in [context(for x in old return {key: f_link(x), value: true})] return new[get value(ks, f_link(item)) = null])[1])"},
        {"f_link", "function(x) string(x.v) + \":\" + string(string length(x.of)) + \":\" + x.of + x.to"},
        {"f_generation", "function(l, cs) (for ps in [split(l, \"::\")] return if count(ps) = 1 then 0 else count((for i in 1..(count(ps) - 1) return if i > 1 and partial[-1] = false then false else list contains(cs, ps[i]))[item = true]))[1]"},
        // the place of an object in instance order: those of the input by label, then the made ones by their creation and their subject (ch. 5.7a)
        {"f_place", "function(l) if not(contains(l, \"::\")) then \"0\" + l else (for ps in [split(l, \"::\")] return string join(for i in 1..count(ps) return if i = count(ps) then \"0\" + ps[i] else \"1\" + substring(string(100000 + number(substring(ps[i], 3))), 2), \"\"))[1]"},
        {"f_order_links", "function(ls, own) concatenate(distinct values(own)[list contains(ls, item)], sort(for l in ls[not(list contains(own, item))] return {l: l, p: f_place(l)}, function(x, y) x.p < y.p).l)"},
        // the segments of a given timeline; a value without periods in its place is a fault
        {"f_tl", "function(v, f, m) if v = null then [] else if v.timeline = null then (if m = null then [] else assert([], false, m)) "
                + "else for g in v.timeline return {a: if g.from = null then \"\" else g.from, b: if g.to = null then \"~\" else g.to, w: get value(g.value, f)}"},
        {"f_ktl", "function(l, k) for g in f_nn(get value(f_inst(l).characteristicTimelines, k)) return "
                + "{a: if g.from = null then \"\" else g.from, b: if g.to = null then \"~\" else g.to, w: true}"},
        {"f_at", "function(t, p0) t[item.a <= p0 and item.b > p0][1].w"},
        {"f_cuts", "function(cs) sort(distinct values(concatenate([\"\"], cs))[item != null and item != \"~\"], function(x, y) x < y)"},
        {"f_r", "function(a) if a = null then null else {n: a, d: 1}"},
        {"f_rin", "function(s) if s = null then null else if contains(s, \"/\") then {n: number(substring before(s, \"/\")), d: number(substring after(s, \"/\"))} else {n: number(s), d: 1}"},
        {"f_rz", "function(a) if a = null then {n: 0, d: 1} else a"},
        // the greatest common divisor by Euclid, in the steps that the digits of the smaller number allow; 1, which is exact
        // as well, where the 34 digits of a remainder do not decide it
        {"f_euclid", "function(a, b) (for g in [(for i in 1..(5 * string length(string(min(a, b))) + 3) return if i = 1 then {a: a, b: b} "
                + "else if partial[-1].b = 0 then partial[-1] else {a: partial[-1].b, b: modulo(partial[-1].a, partial[-1].b)})[-1]] "
                + "return if g.b = 0 and modulo(a, g.a) = 0 and modulo(b, g.a) = 0 then g.a else 1)[1]"},
        // a common factor of two denominators, sought when their product gets long, so that a sum of many fractions keeps a small one
        {"f_gcd", "function(a, b) if string length(string(a * b)) < 15 then 1 else f_euclid(a, b)"},
        {"f_radd", "function(a, b) if a.d = b.d then {n: f_x(a.n + b.n), d: a.d} else (for g in [f_gcd(a.d, b.d)] return "
                + "{n: f_x(f_x(a.n * (b.d / g)) + f_x(b.n * (a.d / g))), d: f_x(a.d * (b.d / g))})[1]"},
        {"f_rsub", "function(a, b) if b = null then null else f_radd(a, {n: -b.n, d: b.d})"},
        {"f_rmul", "function(a, b) {n: f_x(a.n * b.n), d: f_x(a.d * b.d)}"},
        {"f_rdiv", "function(a, b) if a = null then {n: 0, d: 1} else if b = null then null else if b.n = 0 then null "
                + "else if b.n < 0 then {n: -f_x(a.n * b.d), d: -f_x(a.d * b.n)} else {n: f_x(a.n * b.d), d: f_x(a.d * b.n)}"},
        // a fraction as text for the next decision: the shortest decimal where there is one, else n/d in lowest terms, so that
        // one number has one text; padding would use up the digits
        {"f_int", "function(r) (for p in [1, 100, 10000, 1000000, 1000000000, 1000000000000, 1000000000000000] return if p > 1 and partial[-1] != null then partial[-1] else if decimal(f_x(r.n * p), 0) = r.n * p and decimal(f_x(r.d * p), 0) = r.d * p "
                + "then {n: decimal(r.n * p, 0), d: decimal(r.d * p, 0)} else null)[-1]"},
        {"f_low", "function(r) (for g in [f_euclid(abs(r.n), r.d)] return {n: decimal(r.n / g, 0), d: decimal(r.d / g, 0)})[1]"},
        {"f_short", "function(r, k) string length(string(r.n)) + string length(string(r.d)) + k < 33"},
        // whole parts without a common factor: trailing zeros and calendar weights take digits that say nothing
        {"f_red", "function(r) (for h in [f_int(r)] return if h = null then r else (for g in [f_gcd(abs(h.n), h.d)] return {n: decimal(h.n / g, 0), d: decimal(h.d / g, 0)})[1])[1]"},
        // the quotient for a rounding to k decimals: 34 digits decide it while the digits of the parts and k stay below them
        {"f_q", "function(r, k) if r = null then null else (for s in [if f_short(r, k) then r else f_red(r)] return if f_short(s, k) then s.n / s.d "
                + "else assert(0, false, \"" + DIGITS + "\"))[1]"},
        {"f_dec", "function(r) (for k in [0, 2, 5, 10, 15] return if string length(string(decimal(r.n / r.d, k) * r.d)) < 34 and decimal(r.n / r.d, k) * r.d = r.n "
                + "then string(decimal(r.n / r.d, k)) else null)[item != null][1]"},
        {"f_rtext", "function(r, t) if t != null then t else (for g in [f_int(r)] return if g = null then assert(null, false, \"" + DIGITS + "\") else for h in [f_low(g)] return for u in [f_dec(h)] return if u != null then u else string(h.n) + \"/\" + string(h.d))[1][1][1]"},
        {"f_rout", "function(r) if r = null then null else f_rtext(r, f_dec(r))"},
        // the text of a number in a text part (ch. 1.2): in k decimals, or exact without zeros at the end; and that of a day
        {"f_places", "function(r, k) (for m in [f_x(decimal(r.n * 10 ** k / r.d, 0))] return for s in [string(abs(m))] return for p in [if string length(s) > k then s else substring(\"0000000000000000000000000000000000\", 1, k + 1 - string length(s)) + s] "
                + "return (if m < 0 then \"-\" else \"\") + (if k = 0 then p else substring(p, 1, string length(p) - k) + \",\" + substring(p, string length(p) - k + 1)))[1][1][1]"},
        {"f_exact", "function(r) (for k in [(for i in 0..33 return if decimal(r.n / r.d, i) * r.d = r.n then i else null)[item != null][1]] return if k != null then f_places(r, k) else f_rtext(r, null))[1]"},
        {"f_day", "function(s) substring(s, 9, 2) + \"-\" + substring(s, 6, 2) + \"-\" + substring(s, 1, 4)"},
        {"f_fit", "function(r, k) if r = null then null else if f_x(decimal(r.n / r.d, k) * r.d) = r.n then decimal(r.n / r.d, k) else null"},
        {"f_lt", "function(a, b) if a = null or b = null then false else a < b"},
        {"f_le", "function(a, b) if a = null or b = null then false else a <= b"},
        {"f_eqs", "function(a, b) if a = null or b = null then false else a = b"},
        {"f_rlt", "function(a, b) if a = null or b = null then false else f_x(a.n * b.d) < f_x(b.n * a.d)"},
        {"f_rle", "function(a, b) if a = null or b = null then false else f_x(a.n * b.d) <= f_x(b.n * a.d)"},
        {"f_req", "function(a, b) if a = null or b = null then (a = null and b = null) else f_x(a.n * b.d) = f_x(b.n * a.d)"},
        // dates (ch. 3.8): whole units, the month end clamps, an empty count is 0; whole units between two dates
        // a date with its time is a text of 23 characters, so that texts compare as the instants do; f_ms is its time of day
        {"f_time", "function(s) if s = null then null else if string length(s) = 19 then s + \".000\" else s"},
        {"f_whole", "function(ps) if count((for p in ps return if p = floor(p) then null else p)[item != null]) > 0 then assert(false, false, \"EF-046 a part of a date that is not whole\") else true"},
        {"f_text", "function(y, m, d) if y < 1 or y > 9999 then assert(null, false, \"EF-007 or DMN-LIMIT a date outside the years 1 to 9999\") else substring(string(10000 + y), 2, 4) + \"-\" + substring(string(100 + m), 2, 2) + \"-\" + substring(string(100 + d), 2, 2)"},
        {"f_length", "function(y, m) if m = 2 then (if modulo(y, 4) = 0 and (modulo(y, 100) != 0 or modulo(y, 400) = 0) then 29 else 28) else if list contains([4, 6, 9, 11], m) then 30 else 31"},
        {"f_dwith", "function(y, m, d) if y = null or m = null or d = null then null else if not(f_whole([y, m, d])) then null else if abs(y) > 146140482 then assert(null, false, \"EF-007 a date outside its range\") else if m < 1 or m > 12 or d < 1 or d > f_length(y, m) then assert(null, false, \"EF-032 no calendar day\") else f_text(y, m, d)"},
        {"f_clock", "function(r) {h: floor(r / 3600000), i: floor((r - h * 3600000) / 60000), q: r - h * 3600000 - i * 60000, t: \"T\" + substring(string(100 + h), 2, 2) + \":\" + substring(string(100 + i), 2, 2) + \":\" + substring(string(100000 + q), 2, 2) + \".\" + substring(string(100000 + q), 4, 3)}.t"},
        {"f_ms", "function(s) ((number(substring(s, 12, 2)) * 60 + number(substring(s, 15, 2))) * 60 + number(substring(s, 18, 2))) * 1000 + number(substring(s, 21, 3))"},
        {"f_twith", "function(y, m, d, h, i, s, ms) if count([y, m, d, h, i, s, ms][item = null]) > 0 then null else if not(f_whole([y, m, d, h, i, s, ms])) then null else (for t in [f_dwith(y, m, d)] return if h < 0 or h > 23 or i < 0 or i > 59 or s < 0 or s > 59 or ms < 0 or ms > 999 then assert(null, false, \"EF-032 no clock time\") else t + f_clock(((h * 60 + i) * 60 + s) * 1000 + ms))[1]"},
        {"f_far", "function(n, m) if f_z(n) > 4611686018427387904 or f_z(n) < -4611686018427387904 then assert(null, false, \"EF-008 a count out of range\") else assert(null, false, m)"},
        {"f_dplus", "function(s, n, u) if s = null then null else if abs(if n = null then 0 else n) < 4000000 and date(s) + round down(if n = null then 0 else n, 0) * duration(u) >= date(\"0001-01-01\") "
                + "and date(s) + round down(if n = null then 0 else n, 0) * duration(u) <= date(\"9999-12-31\") then string(date(s) + round down(if n = null then 0 else n, 0) * duration(u)) "
                + "else f_far(n, \"EF-007 or DMN-LIMIT a date outside the years 1 to 9999\")"},
        // a step in calendar units keeps the time of day, one in hours or less moves the instant (ch. 3.8)
        {"f_tcal", "function(s, n, u) if s = null then null else f_dplus(substring(s, 1, 10), n, u) + substring(s, 11)"},
        {"f_tstep", "function(s, n, k) if s = null then null else if abs(f_z(n)) >= 1000000000000000 then f_far(n, \"EF-007 a step outside the range of a date\") else (for r in [f_ms(s) + round down(f_z(n), 0) * k] return for q in [floor(r / 86400000)] return f_dplus(substring(s, 1, 10), q, \"P1D\") + f_clock(r - q * 86400000))[1][1]"},
        {"f_pack", "function(s) (12 * date(s).year + date(s).month - 1) * 32 + date(s).day"},
        {"f_days", "function(a, b, k) if a = null or b = null then null else round down((date(b) - date(a)).days / k, 0)"},
        {"f_months", "function(a, b, k) if a = null or b = null then null else round down(round down((f_pack(b) - f_pack(a)) / 32, 0) / k, 0)"},
        // between two instants: whole hours or less; and the day until which whole days count, one back where the last is not complete
        {"f_span", "function(a, b, k) if a = null or b = null then null else round down((f_days(substring(a, 1, 10), substring(b, 1, 10), 1) * 86400000 + f_ms(b) - f_ms(a)) / k, 0)"},
        {"f_until", "function(a, b) if a = null or b = null then null else (for x in [substring(a, 1, 10)] return for y in [substring(b, 1, 10)] return if y > x and f_ms(b) < f_ms(a) then f_dplus(y, -1, \"P1D\") else if y < x and f_ms(b) > f_ms(a) then f_dplus(y, 1, \"P1D\") else y)[1][1]"},
        {"f_easter", "function(j) if j = null then null else if not(f_whole([j])) then null else if j < 1 then assert(null, false, \"EF-007 no Easter Sunday before the year 1\") else {a: modulo(j, 19), b: floor(j / 100), c: modulo(j, 100), d: floor(b / 4), e: modulo(b, 4), g: floor((b - floor((b + 8) / 25) + 1) / 3), h: modulo(19 * a + b - d - g + 15, 30), i: floor(c / 4), k: modulo(c, 4), l: modulo(32 + 2 * e + 2 * i - h - k, 7), m: floor((a + 11 * h + 22 * l) / 451), s: h + l - 7 * m + 114, t: f_text(j, floor(s / 31), modulo(s, 31) + 1)}.t"},
        // the walk to the nth day of a kind (ch. 3.8), in blocks of days: d the day it is at, n the days still to find, g the days since the
        // last one found, u the direction, w the length of the next block, r the day found, e why there is none (an assert within a loop does not end it); and the days after the one date up to the other
        {"f_walkto", "function(d, n, g, u, w) (for room in [if u > 0 then f_days(d, \"9999-12-31\", 1) else f_days(\"0001-01-01\", d, 1)] return if room < 1 then {r: \"\", e: \"EF-007 or DMN-LIMIT a date outside the years 1 to 9999\"} else {d: d, n: n, g: g, u: u, w: if room < w then room else w, r: null})[1]"},
        {"f_walkin", "function(d, n) if abs(n) > 40000 then {r: \"\", e: if abs(n) > 4611686018427387904 then \"EF-008 a count out of range\" else \"DMN-LIMIT a step of more than 40000 days of a kind\"} else f_walkto(d, abs(n), 0, if n > 0 then 1 else -1, 31)"},
        {"f_walkdays", "function(q) for i in 1..q.w return string(date(q.d) + i * q.u * duration(\"P1D\"))"},
        {"f_walk", "function(q, hs) if q.g + (if count(hs) = 0 then q.w + 1 else abs(f_days(q.d, hs[1], 1))) > 40000 then {r: \"\", e: \"EF-009 no day of the kind within 40000 days\"} else if count(hs) >= q.n then {r: hs[q.n]} else f_walkto(f_dplus(q.d, q.w * q.u, \"P1D\"), q.n - count(hs), if count(hs) = 0 then q.g + q.w else q.w - abs(f_days(q.d, hs[-1], 1)), q.u, 366)"},
        {"f_found", "function(q) if q.e = null then q.r else assert(null, false, q.e)"},
        {"f_between", "function(a, b) if a = b then [] else if f_days(if a < b then a else b, if a < b then b else a, 1) > 200000 then assert([], false, \"DMN-LIMIT a count over more than 200000 days\") else for i in 1..abs(f_days(a, b, 1)) return string(date(if a < b then a else b) + i * duration(\"P1D\"))"},
        // records {v, ch, s} of a value: a read of a binder, which ends the Let `t` where it is empty; what came before a record; and rows up to the first that ends a Let
        {"f_need", "function(r, t) if r.s != null or r.v != null then r else {v: null, ch: r.ch, s: t}"},
        {"f_then", "function(ch, r) {v: r.v, ch: concatenate(ch, r.ch), s: r.s}"},
        // what a document that infers nothing from an empty value adds (ch. 1.5): whether the case names a member or a role of
        // an object in a list, whether a mark is a fault, and the members of a composite counted, one after an undetermined one provisionally
        {"f_says", "function(l, k, ns) count((for n in f_nn(get value(f_inst(l), k)) return f_name(n))[list contains(ns, item)]) > 0"},
        {"f_fault", "function(s) if s = null then false else starts with(s, \"!\")"},
        {"f_tally", "function(t, p, v) if t.u then {h: t.h + (if v = true then 1 else 0), f: t.f + (if v = false then 1 else 0), u: true, ch: t.ch, s: null} else {h: t.h + (if v = true then 1 else 0), f: t.f + (if v = false then 1 else 0), "
                + "u: v = null, ch: concatenate(t.ch, p.ch), s: if p.s = \"?\" then null else p.s}"},
        // the outcome k of a default or a chain: d decides w, c conflicts, a gives way, v open with the constant w, o open, ! faults with e.
        // one below `a`, the constant of an open default above it: the outcome r that ends the chain, or the constant for the rest of it
        {"f_const", "function(w, ch) if w = null then {k: \"o\", ch: ch} else {k: \"v\", w: w, ch: ch}"},
        {"f_above", "function(a, r) if a = null then (if r.k = \"a\" then {end: null, on: null} else if r.k = \"v\" then {end: null, on: {w: r.w}} else {end: r, on: null}) else if r.k = \"a\" then {end: null, on: a} "
                + "else if r.k = \"v\" and r.w = a.w then {end: null, on: a} else if r.k = \"d\" and r.w = a.w then {end: {k: \"d\", w: r.w, ch: [], n: r.n, s: r.s}, on: null} else {end: {k: \"o\", ch: []}, on: null}"},
        // the members of a group: a conflict under the path p, or what they agree on
        {"f_agree", "function(rs, p) if count(rs[item.k = \"!\"]) > 0 then rs[item.k = \"!\"][1] else if count(rs[item.k = \"c\"]) > 0 then rs[item.k = \"c\"][1] else if count(distinct values(rs[item.k = \"d\"].w)) > 1 then {k: \"c\", x: p, ch: [\"EF-027\"]} "
                + "else if count(rs[item.k = \"o\"]) > 0 or count(distinct values(rs[item.k = \"d\" or item.k = \"v\"].w)) > 1 then {k: \"o\", ch: []} else if count(rs[item.k = \"d\"]) > 0 then rs[item.k = \"d\"][1] "
                + "else if count(rs[item.k = \"v\"]) > 0 then rs[item.k = \"v\"][1] else {k: \"a\", ch: []}"},
        {"f_each", "function(rs) (for stop in [(if count(rs) = 0 then [] else for i in 1..count(rs) return if rs[i].s != null then i else null)[item != null][1]] return if stop = null then {ch: flatten(rs.ch), s: null} else {ch: flatten((for i in 1..stop return rs[i]).ch), s: rs[stop].s})[1]"},
        // powers and square roots of a fraction (ch. 2.2); `x` is the base before its power `p`
        {"f_pow", "function(x, n) if x = null then null else if n = 0 then {n: 1, d: 1} else (for p in [(for i in 1..abs(n) return if i = 1 then x else f_rmul(partial[-1], x))[-1]] return if n < 0 then f_rdiv({n: 1, d: 1}, p) else p)[1]"},
        {"f_isqrt", "function(m) if m = 0 then 0 else (for a in [sqrt(m)] return for b in [floor((a + m / a) / 2, 0)] return max([b - 1, b, b + 1][item >= 0 and item * item <= m]))[1][1]"},
        {"f_root", "function(x, p) if x = null or x.n < 0 or p = null then null else (for a in [f_isqrt(p.n)] return for b in [f_isqrt(p.d)] return if a * a = p.n and b * b = p.d then {n: a, d: b} else assert(null, false, \"EF-045 an irrational root without a rounding\"))[1][1]"},
        {"f_rootr", "function(x, p, mode, k) if x = null or x.n < 0 or p = null then null else (for s in [f_x(p.n * 100 ** k)] return for t in [f_isqrt(floor(s / p.d, 0))] return for up in [if t * t * p.d = s then 0 else if mode = \"ceiling\" or mode = \"awayFromZero\" then 1 "
                + "else if mode = \"halfAwayFromZero\" and (2 * t + 1) * (2 * t + 1) * p.d <= 4 * s then 1 else 0] return (t + up) / 10 ** k)[1][1][1]"},
        {"f_clamp", "function(x, lo, hi) if x = null then null else if hi != null and (if lo != null and x < lo then lo else x) > hi then hi else if lo != null and x < lo then lo else x"},
        // buckets of k months: the first day of the one that holds a day, and of the next one
        {"f_ym", "function(c) date(c).year * 12 + date(c).month"},
        // the periods of k months of a grid that starts on D: each wall is counted from D itself, so a clamped one does not move the next (ch. 3.2)
        {"f_wi", "function(c, k, D) (for i in [floor((f_ym(c) - f_ym(D)) / k, 0)] return if f_dplus(D, i * k, \"P1M\") > c then i - 1 else i)[1]"},
        {"f_bs", "function(c, k, D) if D != null then f_dplus(D, f_wi(c, k, D) * k, \"P1M\") else if k = 1 then substring(c, 1, 7) + \"-01\" else substring(c, 1, 4) + \"-01-01\""},
        {"f_bn", "function(c, k, D) if D != null then f_dplus(D, (f_wi(c, k, D) + 1) * k, \"P1M\") else f_dplus(f_bs(c, k, D), k, \"P1M\")"},
        // the days on which a truth per bucket can change, and every bucket from the first to the last of the days
        {"f_edges", "function(cs, k) flatten(for c in distinct values(cs)[item != null and item != \"\" and item != \"~\"] return [f_bs(c, k, null), f_bn(c, k, null)])"},
        {"f_grid", "function(cs, k, D) if count(cs) < 2 then [] else if D != null then (for i in f_wi(cs[2], k, D)..(f_wi(cs[-1], k, D) + 1) return f_dplus(D, i * k, \"P1M\")) "
                + "else for i in 0..(f_months(f_bs(cs[2], k, D), f_bs(cs[-1], k, D), k) + 1) return f_dplus(f_bs(cs[2], k, D), i * k, \"P1M\")"},
        // the days within the bucket of q on which something changes, its first day included; before every change all days are alike
        {"f_within", "function(cs, q, k) if q = \"\" then [\"\"] else for lo in [f_bs(q, k, null)] return for hi in [f_bn(q, k, null)] return concatenate([lo], cs[item != null and item > lo and item < hi])"},
        // the periods of a characteristic, clipped to the bucket of q; an open one has no count (ch. 3.1)
        {"f_clip", "function(t, q, k, D) if count(t[item.w = true and (item.a = \"\" or item.b = \"~\")]) > 0 then assert([], false, \"DMN-LIMIT a day count over an open period\") "
                + "else if q = \"\" then [] else for lo in [f_bs(q, k, D)] return for hi in [f_bn(q, k, D)] return for s in t[item.w = true and item.a < hi and item.b > lo and item.a < item.b] "
                + "return {a: if s.a < lo then lo else s.a, b: if s.b > hi then hi else s.b}"},
        {"f_daylist", "function(a, b) for i in 1..f_days(a, b, 1) return string(date(a) + (i - 1) * duration(\"P1D\"))"},
        {"f_digits", "function(s, n) s != null and string length(s) = n and replace(s, \"[0-9]\", \"\") = \"\""},
        {"f_first", "function(l) if count(l) = 0 then null else sort(l, function(x, y) x < y)[1]"},
        {"f_last", "function(l) if count(l) = 0 then null else sort(l, function(x, y) x > y)[1]"},
        // the sum of the magnitudes bounds every partial sum
        {"f_sum", "function(l) if count(l) = 0 then null else if f_x(sum(for x in l return abs(x))) = null then null else sum(l)"},
        // an exact sum of fractions, over the engine's `partial` (the results of the loop so far)
        {"f_rsum", "function(l) if count(l) = 0 then null else (for i in 1..count(l) return if i = 1 then l[1] else f_radd(partial[-1], l[i]))[-1]"},
        // an allocation (ch. 4.2): a share is capped, then floored; r holds per recipient the weight v, the cap m and the key k
        {"f_neg", "function(v) v != null and v.n < 0"},
        {"f_pos", "function(v) if v.n < 0 then {n: 0, d: 1} else v"},
        {"f_least", "function(v, m) if m = null or f_neg(m) then v else if f_rlt(m, v) then m else v"},
        {"f_floor", "function(v, k) if k = null then f_red(v) else {n: floor(f_q(v, k), k), d: 1}"},
        {"f_part", "function(a, w, t, m, k) f_floor(f_least(if t.n = 0 then {n: 0, d: 1} else f_rdiv(f_rmul(a, w), t), m), k)"},
        {"f_badcap", "function(m, c) if c and (m = null or f_neg(m)) then [\"EF-030\"] else []"},
        {"f_rest", "function(a, l) if count(l) = 0 then a else f_red(f_rsub(a, f_rsum(l)))"},
        {"f_split", "function(a, rs, k, c) (for ws in [for r in rs return if r.v = null then null else f_pos(r.v)] return (for t in [f_rz(f_rsum(ws[item != null]))] return (for sh in [for i in 1..count(rs) return "
                + "{q: rs[i].q, y: if ws[i] = null or t.n = 0 then null else f_part(a, ws[i], t, rs[i].m, k), ch: concatenate(if ws[i] = null then [\"EF-028\"] else if f_neg(rs[i].v) then [\"EF-038\"] else [], "
                + "if ws[i] = null or t.n = 0 then [] else f_badcap(rs[i].m, c))}] return {sh: sh, rest: if t.n = 0 then null else f_rest(a, sh.y[item != null])})[1])[1])[1]"},
        // the groups in order: each divides what the groups before it left
        {"f_order", "function(ks, down) concatenate(sort(distinct values(ks)[item != null], function(x, y) if down then x > y else x < y), if count(ks[item = null]) > 0 then [null] else [])"},
        {"f_group", "function(z, g, k, c) (for ws in [for r in g return f_pos(f_rz(r.v))] return (for t in [f_rsum(ws)] return for i in 1..count(g) return "
                + "{q: g[i].q, y: f_pos(f_part(z, ws[i], t, g[i].m, k)), ch: concatenate(if g[i].v = null then [\"EF-029\"] else [], f_badcap(g[i].m, c))})[1])[1]"},
        {"f_ordered", "function(a, rs, ks, k, c) (for gs in [for i in 1..count(ks) return (for z in [if i = 1 then a else partial[-1].z] return (for sh in [f_group(z, rs[item.k = ks[i]], k, c)] return "
                + "{sh: sh, z: f_pos(f_rest(z, sh.y))})[1])[1]] return (for sh in [flatten(gs.sh)] return {sh: sh, rest: f_rest(a, sh.y)})[1])[1]"},
        // on a conflict of unordered groups nothing is written: the input stands
        {"f_keep", "function(g, i) if g.x = null then g else {n: null, s: [], w: i, x: g.x, ch: g.ch}"},
        // merge the periods of a cut set to maximal runs and drop the empty ones
        {"f_starts", "function(ps) (for i in 1..count(ps) return if i = 1 then 1 else if ps[i].w = ps[i - 1].w then null else i)[item != null]"},
        {"f_runs", "function(ps, st) (for m in 1..count(st) return {a: ps[st[m]].a, b: if m = count(st) then \"~\" else ps[st[m + 1]].a, w: ps[st[m]].w})[item.w != null]"},
        // position of a day on the grid, times the common denominator of its period lengths (exact)
        {"f_pday", "function(s) (date(s) - date(\"0001-01-01\")).days"},
        {"f_pmonth", "function(s) (date(s).year * 12 + date(s).month) * 377580 + (date(s).day - 1) * "
                + "(377580 / (date(date(s).year, date(s).month, 1) + duration(\"P1M\") - date(date(s).year, date(s).month, 1)).days)"},
        {"f_pyear", "function(s) date(s).year * 133590 + (date(s) - date(date(s).year, 1, 1)).days * "
                + "(133590 / (date(date(s).year + 1, 1, 1) - date(date(s).year, 1, 1)).days)"},
        {"f_pwall", "function(s, k, D, u) (for i in [f_wi(s, k, D)] return for a in [f_dplus(D, i * k, \"P1M\")] return i * u + f_days(a, s, 1) * (u / f_days(a, f_dplus(D, (i + 1) * k, \"P1M\"), 1)))[1][1]"},
    };
    private static final Pattern NAME = Pattern.compile("\\bf_\\w+");

    private Helpers() {}

    /** the body with the helpers it needs and the given entries between them and the body; `made` are the decisions that make objects it can meet */
    static String wrap(String body, List<String> entries, List<String> made) {
        Set<String> need = new HashSet<>();
        List<String> todo = new ArrayList<>(entries);
        todo.add(body);
        while (!todo.isEmpty()) {
            Matcher m = NAME.matcher(todo.removeLast());
            while (m.find())
                if (need.add(m.group()))
                    for (String[] h : ALL) if (h[0].equals(m.group())) todo.add(h[1]);
        }
        StringBuilder out = new StringBuilder("{\n");
        for (String[] h : ALL) if (need.contains(h[0])) out.append("  ").append(h[0]).append(": ").append(h[0].equals("f_all") && !made.isEmpty() ? "concatenate(given.instances, " + String.join(", ", made) + ")" : h[1]).append(",\n");
        for (String e : entries) out.append("  ").append(e).append(",\n");
        return out.append("  result: ").append(body).append("\n}.result").toString();
    }
}
