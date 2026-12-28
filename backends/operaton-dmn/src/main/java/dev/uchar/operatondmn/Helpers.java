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
        {"f_nums", "function(v) if v = null then [] else if v.timeline = null then [v.number][item != null] else v.timeline.value.number"},
        {"f_nn", "function(l) if l = null then [] else l"},
        {"f_z", "function(a) if a = null then 0 else a"},
        {"f_x", "function(v) if v = null then null else if string length(string(v)) < 34 then v else assert(v, false, \"" + DIGITS + "\")"},
        // the evaluation date and a parameter, which a case that does not give them cannot read (EF-011, EF-014)
        {"f_today", "function(u) if asOfDate = null then assert(null, false, \"EF-011 no evaluation date\") else asOfDate"},
        {"f_par", "function(n) if get value(parameters, n) = null then assert(null, false, \"EF-014 \" + n) else get value(parameters, n)"},
        // the objects of the input by their label
        {"f_ix", "context(for x in instances return {key: x.label, value: x})"},
        {"f_inst", "function(l) get value(f_ix, l)"},
        {"f_in", "function(l, a) get value(f_inst(l).attributes, a)"},
        {"f_is", "function(l, ts) list contains(ts, f_inst(l).objectType)"},
        {"f_has", "function(l, k) list contains(f_nn(f_inst(l).characteristics), k)"},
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
        {"f_radd", "function(a, b) if a.d = b.d then {n: f_x(a.n + b.n), d: a.d} else {n: f_x(f_x(a.n * b.d) + f_x(b.n * a.d)), d: f_x(a.d * b.d)}"},
        {"f_rsub", "function(a, b) if a.d = b.d then {n: f_x(a.n - b.n), d: a.d} else {n: f_x(f_x(a.n * b.d) - f_x(b.n * a.d)), d: f_x(a.d * b.d)}"},
        {"f_rmul", "function(a, b) {n: f_x(a.n * b.n), d: f_x(a.d * b.d)}"},
        {"f_rdiv", "function(a, b) if a = null then {n: 0, d: 1} else if b = null then null else if b.n = 0 then null "
                + "else if b.n < 0 then {n: -f_x(a.n * b.d), d: -f_x(a.d * b.n)} else {n: f_x(a.n * b.d), d: f_x(a.d * b.n)}"},
        // the quotient for a rounding to k decimals: 34 digits decide it while the digits of the parts and k stay below them
        {"f_q", "function(r, k) if r = null then null else if string length(string(r.n)) + string length(string(r.d)) + k < 33 then r.n / r.d "
                + "else assert(0, false, \"" + DIGITS + "\")"},
        // a fraction as text for the next decision: the shortest decimal where there is one, else n/d without the
        // common factors that units and calendars bring in; padding would use up the digits
        {"f_low", "function(r) (for p in [1, 2, 2, 2, 2, 2, 2, 3, 3, 3, 5, 5, 5, 5, 5, 5, 7, 29, 31, 61, 73] return if p = 1 then r "
                + "else if modulo(partial[-1].n, p) = 0 and modulo(partial[-1].d, p) = 0 then {n: partial[-1].n / p, d: partial[-1].d / p} else partial[-1])[-1]"},
        {"f_dec", "function(r) (for k in [0, 2, 5, 10, 15] return if string length(string(decimal(r.n / r.d, k) * r.d)) < 34 and decimal(r.n / r.d, k) * r.d = r.n "
                + "then string(decimal(r.n / r.d, k)) else null)[item != null][1]"},
        {"f_rtext", "function(r, t) if t != null then t else string(f_low(r).n) + \"/\" + string(f_low(r).d)"},
        {"f_rout", "function(r) if r = null then null else f_rtext(r, f_dec(r))"},
        {"f_fit", "function(r, k) if r = null then null else if f_x(decimal(r.n / r.d, k) * r.d) = r.n then decimal(r.n / r.d, k) else null"},
        {"f_lt", "function(a, b) if a = null or b = null then false else a < b"},
        {"f_le", "function(a, b) if a = null or b = null then false else a <= b"},
        {"f_eqs", "function(a, b) if a = null or b = null then false else a = b"},
        {"f_rlt", "function(a, b) if a = null or b = null then false else f_x(a.n * b.d) < f_x(b.n * a.d)"},
        {"f_rle", "function(a, b) if a = null or b = null then false else f_x(a.n * b.d) <= f_x(b.n * a.d)"},
        {"f_req", "function(a, b) if a = null or b = null then (a = null and b = null) else f_x(a.n * b.d) = f_x(b.n * a.d)"},
        // dates (ch. 3.8): whole units, the month end clamps, an empty count is 0; whole units between two dates
        {"f_dplus", "function(s, n, u) if s = null then null else if abs(if n = null then 0 else n) < 4000000 and date(s) + round down(if n = null then 0 else n, 0) * duration(u) >= date(\"0001-01-01\") "
                + "and date(s) + round down(if n = null then 0 else n, 0) * duration(u) <= date(\"9999-12-31\") then string(date(s) + round down(if n = null then 0 else n, 0) * duration(u)) "
                + "else assert(null, false, \"EF-007 or DMN-LIMIT a date outside the years 1 to 9999\")"},
        {"f_pack", "function(s) (12 * date(s).year + date(s).month - 1) * 32 + date(s).day"},
        {"f_days", "function(a, b, k) if a = null or b = null then null else round down((date(b) - date(a)).days / k, 0)"},
        {"f_months", "function(a, b, k) if a = null or b = null then null else round down(round down((f_pack(b) - f_pack(a)) / 32, 0) / k, 0)"},
        {"f_clamp", "function(x, lo, hi) if x = null then null else if hi != null and (if lo != null and x < lo then lo else x) > hi then hi else if lo != null and x < lo then lo else x"},
        {"f_first", "function(l) if count(l) = 0 then null else sort(l, function(x, y) x < y)[1]"},
        {"f_last", "function(l) if count(l) = 0 then null else sort(l, function(x, y) x > y)[1]"},
        // the sum of the magnitudes bounds every partial sum
        {"f_sum", "function(l) if count(l) = 0 then null else if f_x(sum(for x in l return abs(x))) = null then null else sum(l)"},
        // an exact sum of fractions, over the engine's `partial` (the results of the loop so far)
        {"f_rsum", "function(l) if count(l) = 0 then null else (for i in 1..count(l) return if i = 1 then l[1] else f_radd(partial[-1], l[i]))[-1]"},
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
    };
    private static final Pattern NAME = Pattern.compile("\\bf_\\w+");

    private Helpers() {}

    /** the body with the helpers it needs and the given entries between them and the body */
    static String wrap(String body, List<String> entries) {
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
        for (String[] h : ALL) if (need.contains(h[0])) out.append("  ").append(h[0]).append(": ").append(h[1]).append(",\n");
        for (String e : entries) out.append("  ").append(e).append(",\n");
        return out.append("  result: ").append(body).append("\n}.result").toString();
    }
}
