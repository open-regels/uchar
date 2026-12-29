# Operaton DMN backend: construct inventory and lowering design

Status: working note of the card `operaton-dmn-backend`
(`backlog/doing/20261228-operaton-dmn-backend.md`). Phase 1 (inventory, §1–2)
and the design spike (§3) are done; phase 2, the backend in
`backends/operaton-dmn/`, has started (§5). The spike's Python prototype is
in the git history (49b21ee2e).

## 1. Target models and what they use

### 1.1 The PRA prognosis (`pa_prognose_2026.dmn`, open-regels/pa)

The first DMN the edge-rule-engine had to evaluate, and the model the
backend's output will be compared with in style and size. Hand-written
DMN, not RegelSpraak; it shows what a RegelSpraak version of the same
rules would need.

- 18 decisions, all FEEL literal expressions; no decision tables, no
  BKMs, no `extensionElements`. About 454 lines of FEEL, about 31
  parameters in a constant parameter decision.
- **No timelines.** One tax year (2026, refused otherwise) and one
  `peildatum`. A partial year (AOW age reached during the year) is not
  computed but reported as not computable. Periods appear only as
  overlap tests in the deduplication of income sources and as
  `12 - month(peildatum)` for the remaining instalments; the caller
  splits every source into realised and expected amounts.
- **Defaults as nested if/else**: ordered reason chains, a priority
  "source BRON over BURGER, then input order", a three-tier status.
- **Lists over one one-to-many relation** (person → income sources):
  filters, `for … return`, `some`/`every`, `sum`/`count` behind a
  null guard, `sort` with a comparator, `context put`, lookup of a
  parameter by code. The pairwise deduplication uses Operaton's
  non-standard `partial` and is the hardest part to state in
  RegelSpraak.
- **FEEL functions defined inside a context, within one literal
  expression** (`{ parameter: function(c) …, resultaat: … }.resultaat`),
  deployed and running on Operaton 2.1.5 today. This answers the first
  question of the spike in practice: per-decision helper functions work;
  what remains to check is only that no function has to cross a
  decision boundary.
- Traceability is informal: functional-design codes (F01–F12, D02–D22)
  in names and descriptions, source URLs in the parameter data, no
  references to articles of law.

RegelSpraak constructs a port would need: one object type with a role
to a set of income sources, aggregations and filters over it,
parameters, date comparison and month extraction, initialisation /
`Afwijking van` defaults. No `TimelineFacet`.

### 1.2 TOKA (Belastingdienst course casus, `toka/`)

29 slices. Heavy on fact types and roles (116 `FactType`, 17
`RoleBinding`), 6 `Allocation` (verdeling), 5 `Aggregation`, one each of
`ObjectCreation`, `Consistency`, `Rounding`. Every slice declares a
named `Timeline` grid (a variable quarter), but no slice uses a
`TimelineFacet`.

### 1.3 ALEF's own material (belastingdienst/ALEF)

- No real law-based sample project; all rule content is MPS model XML
  in test solutions. The usable candidates:
  - `solutions/test/Tijdspraak/models/Renteplichtig.mps`
    (invorderingsrente): small, tax-relevant, timelines, a service
    entrypoint and a test. Best candidate for the timeline lowering.
  - `solutions/Test_Spraken` (web-shop order and discount domain):
    about 175 rules, 20 fact types, 23 aggregations, 23 consistency
    rules, no timelines. Breadth, not coherence.
- No plain RegelSpraak text in the repository: text exists only after
  ALEF has run once.
- **Export routes**, best first:
  1. the IVO/SMI JSON export (`languages/modelNaarJson`, menu "IVO
     export (*.json)"): object model, rule groups, services, parameter
     sets, validity, `bronverwijzing`, rule text as templates. Very
     likely the "better JSON export".
  2. the HTML documentation (`solutions/html.genplan`), rendered by the
     same `RegelspraakRenderer` as the editor, with cross-link markup
     to strip. Text close to RegelSpraak, not verified byte for byte.
- **Traceability in ALEF**: legal references are first-class
  (`JuriConnectWetsReferentie`: BWB number, article, lid, dates) and
  reach the HTML and the SMI JSON. The generated Java service does
  **not** return a trace: `MUniverse` is created without a tracer, and
  the `@AlefRule(link=…)` annotations hold MPS node URLs that resolve
  only while a local ALEF/MPS runs. So a usable trace has to be built
  on the uchar route; ALEF's service can serve as an oracle for values,
  not for traces.

### 1.4 The golden corpus

411 goldens, built to cover the IR. Counts of goldens using a construct
that is hard for DMN: `PrioritizedDefaults` 58 (40 from RegelSpraak
`Afwijking van …`, 6 Catala, 1 F-logic, 11 IR only), `ExceptionGroup`
13, `TimelineFacet` 50 (38 from RegelSpraak), `timeProportionalPart` 6,
`WholePeriod` 17, `TimeWindow` 9, `QuantifierFold` 36, `Aggregation`
123, `ObjectCreation` 27, `FactCreation` 11, `Allocation` 20,
`FunctionDef`/`Invoke` 3, `Let` 30.

### 1.5 Conclusion of the inventory

The near-term demand (the PRA, TOKA, most of `Test_Spraken`) needs no
timelines: object sets with roles, aggregations, defaults, parameters,
dates. Timelines are needed for ALEF's Tijdspraak material and for any
monthly entitlement (zorgtoeslag-like rules), which is where the
strategic value lies. Hence the order of the spike: first the general
lowering with the empty semantics and defaults, then timelines.

## 2. Findings that shape the lowering

- **Empty is not FEEL null.** RUNTIME-SEMANTICS ch. 1.2–1.4 fixes
  "empty = 0" coalescing for plus, minus, times and percentage
  (`5 + leeg = 5`), propagation on the left of `verminderd met`, and
  division by empty or zero giving empty plus a §9.5 channel fact;
  ch. 1.4 rejects FEEL's null propagation explicitly. Every arithmetic
  node therefore lowers to a call of a generated helper, not to a bare
  FEEL operator. This touches every model, not only the hard
  constructs.
- **The fixpoint is acyclic and stratified** (RS ch. 5.1–5.3, WF-045,
  WF-046): apart from creation recursion and instance-ordered cycles,
  the rule set orders into a DRD. Those two exceptions are refused.
- **A default decides only with a filled consequence** (RS ch. 7.1):
  an empty consequence falls through to the next default, which a plain
  FIRST table does not do. The lowering is a nested `if` over
  "justification holds and consequence filled", not a FIRST table.
- **Traceability lives in `statuteAnnotations`, `source` and the
  readings** (IR-SPEC ch. 3.1, 6.1; RS ch. 5.12, 5.12a). The readings
  and end state are the normative account of a decision (gate 17), and
  the toolchain's explanation renders from them. The trace output of the
  DMN should follow that contract, so it can be compared with ref and
  Drools mechanically.

## 3. The spike (2026-12-28)

**Outcome: the approach works.** One generator (`spike/lower.py`) lowers
the IR; `spike/run.py` evaluates every case on Operaton 2.1.5 and on the
edge-rule-engine and compares with the hand-written expectations.

| Zone | Goldens with cases | Played | Failed | Refused by name |
|---|---|---|---|---|
| `corpus/golden` | 451 | 212 (623 cases) | 0 | 239 |
| `toka/cases` | 29 | 18 | 0 | 11 |

The two engines gave the same result on every one of those cases. Five
deliberately broken lowerings were each caught by the runner. Played is
less than half, and uneven: before date arithmetic was added it was 15 of
the 59 goldens with a `TimelineFacet` and 37 of the 67 with
`PrioritizedDefaults`. ref, Clingo and the seventeen gates were not run.

### 3.1 What Operaton allows

- A FEEL function in a context can be applied per period inside one
  literal expression. It cannot cross a decision, call itself or be
  passed as an argument (the result is null, without an error). So every
  literal expression carries its own helpers and the generator expands
  the rest.
- **A number that crosses a decision becomes a double**, and FEEL has 34
  digits: `(1/3) * 3 = 1` is false. The IR computes with exact rationals.
  Numbers therefore cross as text, and a value that can be a fraction is
  a numerator and a denominator (`"1250/12"`).
- A sum of fractions needs `partial`, which is not standard FEEL. Both
  engines have it, and `pa_prognose_2026` already uses it.

### 3.2 The lowering

1. **Shape**: one decision per derived member, one per fact type (its
   links), one per consistency rule, and `outcome`, which gives all.
   Input is the `input` of a `uchar-case-v0` document, unchanged.
2. **Empty**: generated helpers, per operator of RS ch. 1.2.
3. **Defaults**: the stack becomes a list of candidates in priority
   order; the first that is justified *and* has a value decides. Nested
   and unordered exception groups reconcile in the same expression, and
   the inherited stack (RS ch. 7.10) is composed by the generator.
4. **Timelines**: collect the change dates of everything the expression
   reads, evaluate the scalar expression per period, merge equal
   neighbours. Defaults per period (RS ch. 7.11) need nothing extra.
5. **Temporal total**: value times length per period, with the length in
   whole multiples of a common denominator, so part of a month is exact.
6. **Units**: static. The generator does the algebra of RS ch. 2.6 and
   writes only constant factors.
7. **Channel facts** (§9.5): a second expression beside the value.
   EF-006 and EF-016 become a field `f`, because DMN cannot raise a
   fault; the caller must check it. EF-036 (a total over an open period)
   gives null without a marker and still needs one.
8. **Trace**: every row names the rule or default that decided and its
   `statuteAnnotations`, per period for a timeline. The decision also
   carries them in `extensionElements`, which Operaton accepts.

`spike/example/maandtoeslag` shows it from RegelSpraak source: a monthly
allowance with a partner from July and a premium that changes in July,
totalled over the year. Amounts and articles are fictitious.

### 3.3 Limits

- **Refused, largest first**: object creation (31), allocation (21),
  `inferFromEmpty: false` (18), list folds (17), a division inside a
  condition (17), `WholePeriod` (14), day count and time-proportional
  part (11), fact creation (9), uniqueness (8). Allocation matters most
  for ALEF models: it is 6 of the 11 TOKA refusals. Day count, whole
  period and time-proportional part look feasible with the periods of
  point 4; allocation as a computation over the recipients. Creation is
  the one that may not fit DMN.
- **Scale**: fine for one citizen, not for bulk. The example took 7 ms on
  Operaton for 1 person, 81 ms for 10, 4.7 s for 100 and 77 s for 400
  (edge: 1.4 s for 400). A timeline of 240 periods took 1.6 s. Single
  runs. Every read searches the list of instances again; keyed contexts
  should help and have not been tried.
- **Precision**: exact up to 34 digits in the numerator and denominator.
  Beyond that FEEL rounds silently; the backend needs a guard.
- **Readability**: the DMN is for machines. People read the RegelSpraak
  and the trace.
- **A caution from the spike**: an attribute and a characteristic may
  share a name. The first version confused the two.

## 4. Recommendation and open questions

- Build the backend in Java, beside `backends/drools`: it can reuse that
  loader, and the toolchain's CLI can call it. Keep the refusal register
  and give it the same kind of gate as Clingo (`EXPECTED_CHANNEL`).
- Order: a guard for precision and EF-036, keyed lookups, day count and
  whole period, allocation; then decide on creation.
- Shape the trace after the readings of RS ch. 5.12, so it can be
  compared with ref and Drools. The spike names the deciding rule and
  its articles, not yet the values that were read.
- `Uitzondering op` / `Afwijking van` is uchar's dialect extension
  (`frontends/regelspraak/grammar/DIVERGENCES.md` §4). Official
  RegelSpraak v2.3.0 has no exception construct, so ALEF models need the
  timelines and the empty rules, not the defaults.
- Which RegelSpraak model stands for the PRA, whose DMN is hand-written?
- Can ALEF be run headless here (it needs an MPS home) to produce the
  SMI JSON, and the Java service for the comparison of values?

## 5. The backend (phase 2, 2026-12-28)

The Java backend replaces the prototype. Where this section differs from
§3 and §4, this section holds.

| Zone | With cases | Played | Failed | Known deviation | Refused |
|---|---|---|---|---|---|
| `corpus/golden` | 451 | 450 (1278 cases) | 0 | 1 | 0 |
| `toka/cases` | 29 | 29 | 0 | 0 | 0 |
| `corpus/red` | 80 | 80 | 0 | 0 | 0 |

Both engines give the same result on every golden and TOKA case played.
The red cases check that the evaluation stops with the right fault.

- **Faults stop the evaluation** (corrects §3.2 point 7). `assert` raises an
  error on both engines, so EF-006, EF-016, EF-036, the defects of the case
  input and a number that may have reached 34 digits are no longer a field or a
  null. Operaton's REST answer does not carry the code; its log and the
  edge-rule-engine do.
- **What is not reached must not fault.** FEEL evaluates both sides of `and`
  and every entry of a context. Composite conditions, candidates and values are
  therefore lowered to nested `if`s, in the order of RS ch. 5.10. A quantifier
  fold whose test can stop the evaluation reads its members in the order of
  RS ch. 5.7a, up to the one that settles the outcome.
- **One known deviation**: `date-with-parts` has a case in the year 12026.
- **Speed** (corrects §3.3): keyed contexts and a smaller result take the example
  for 400 persons from 77 s to 0.8 s on Operaton (edge 0.5 s). Single runs.
- **Digits**: a sum of fractions takes a common denominator and a fraction is
  reduced before it is rounded. The yearly total of the example, which adds
  amounts in twelfths over exact lengths of periods, is exact up to an income of
  15 digits and stops above it.
- **Compared with ALEF's own Java.** The rule classes that ALEF 14.10.1 generates
  for its test model Renteplichtig, which its REST service calls, and the DMN
  of the same export gave the same exact fractions for 2400 random payments
  (10619 values, due dates 2005 to 2040) and for five payments with empty
  input, on both engines. The first run found a defect here: one payment in
  eleven stopped on the digits, because sums multiplied their denominators
  (`test/golden/sum-of-many-fractions`). One model, without fact types.
- **The two unexplained TOKA refusals were mistakes of the prototype**: names
  match without regard to case (IR-SPEC ch. 2.1), and a side without a unit
  adopts the other's. TOKA-24 now plays; TOKA-25 is refused for its date with a
  time.
- **The loader of `backends/drools` is not reused** (corrects §4). Its records
  keep an older shape of the document with side tables; the lowering reads the
  wire, as `backends/clingo` does.
- A date outside the years 1 to 9999 stops the evaluation, where uchar's range
  is wider.

- **Day count and whole period** (RS ch. 3.8, 3.9). The cut set gets the first
  days of the buckets, so each period of a target lies in one bucket, or in a
  run of buckets that all read alike. A day count visits every bucket between
  the first and the last change; its day-kind tests are asked of each day. A
  whole period is a truth per bucket in the condition of a writer over time,
  and one truth over the touched buckets elsewhere. Refused: a qualifier inside
  a value over time, a leeg or gevuld test per bucket, and a day count over
  more than one characteristic; the reference interpreter has no reading for
  these either. A day count over an open period stops the evaluation.
- **A model from ALEF.** `Renteplichtig`, a test model of ALEF, exported as SMI
  JSON by ALEF 14.10.1 and converted by a throwaway script with edits by hand,
  gives on both engines every value of ALEF's own test: days, monthly interest
  as exact fractions (5/6, 100/3, 20/9) and the total of 178. The model is not
  in this repository. 100 payments take 0.4 s on Operaton, one payment over 20
  years 0.04 s (single runs).

- **Allocation** (RS ch. 4). One decision per allocation gives the shares and
  the rest; each member reads them as candidates beside its other writers, so
  a clash or an amount that does not fit is found where every other is. All
  three ways of dividing, the maximum, the rounding, the units and the facts on
  the §9.5 channel are lowered. Refused: an order by something other than a
  number or a date, and an allocation beside a defaults group on one member.
- **Validity windows** (RS ch. 8.2) gate a writer, a defaults group, an
  allocation and a consistency. Refused on a time-dependent member, where the
  spec leaves the reading open.
- **Allocation compared with ALEF's own Java**, for ten rules of two of its test
  models, on both engines: its own 33 test cases for those rules and 2000 random
  situations, 0 different. ALEF and uchar do differ in situations that a model
  can rule out, and here the DMN follows uchar:

  | Situation | ALEF 14.10.1 | uchar |
  |---|---|---|
  | the amount to divide is empty | every share 0 | nothing written |
  | the amount is negative, no order | every share 0 | negative shares |
  | no recipients | the rest is the whole amount | nothing written |
  | an empty weight | error | left out, or 0 within an order; EF-028, EF-029 |
  | a negative weight | takes part, so a negative share | counts as 0, EF-038 |
  | every weight 0, no order | every share 0 | nothing written |
  | a negative maximum | a negative share | no maximum, EF-030 |
  | an empty order value | error | last in the order |

  ALEF can also say three things that uchar cannot: a maximum with equal
  shares, an order by more than one attribute, and several allocations on one
  attribute, each for its own years (WF-026).

- **Object creation** (RS ch. 5.5; corrects §3.3, which doubted that it fits
  DMN). One decision per creation gives the objects it makes, in the form of an
  object of the input, so every read, fold, default and timeline meets them as
  it meets the others. An assigned value is the input value of the made object.
  The made objects are part of the outcome, with their rule and statute. A made
  object can be the subject of another creation. Refused: an undetermined back-link (EF-018), and a characteristic or
  a division on a time-dependent member. 400 subjects with two made objects each
  take 0.9 s on Operaton and 0.3 s on the edge-rule-engine (single runs).
- **Creation compared with ALEF's own Java** (`aggregatieObjectCreatie`, a test
  model of ALEF, without edits): its own test case and 1000 random situations,
  empty and negative amounts included, 0 different on both engines.
- **Compared with the reference interpreter on random cases**
  (`test/differential.py`): the end states of 10920 cases over the 273 goldens
  that play, 68731 values and 1355 channel codes, 0 different on both engines.
  Documents with a reciprocal fact type are left out. The ten allocation rules of ALEF, compared the same way
  in 4000 situations, confirm the column "uchar" of the table above.
- **A difference inside uchar**: a value that a creation assigns with a division
  by zero deposits EF-005 (RS ch. 5.6). The Clingo backend does so and the Drools
  backend refuses the form, but the reference interpreter evaluates the value
  once, at the creation, and its channel is empty at the end. No golden has the
  form. This backend deposits.

- **Creation of facts** (RS ch. 5.5). One decision per creation gives the links
  it lays, with the rule and statute; the decision of the fact type adds them to
  those of the input. A second filler of a to-one role stops the evaluation
  (EF-017), also where no rule reads the relation. Refused: a relation in which
  another rule makes the one object of a to-one role, because the order of the
  two would count.
- **Uniqueness** (RS ch. 5.9), with a scope, a union of sources, keys of more
  parts and a key over time. Refused: a key that is a number without declared
  decimals. 400 ships with their links, made cargo and three uniqueness rules
  take 0.9 s on Operaton and 0.3 s on the edge-rule-engine (single runs).
- **Compared again with the reference interpreter**, now with every link:
  6512 random cases over 296 documents (goldens, TOKA, own tests), 42473 values,
  3596 links, 904 channel codes, 0 different on both engines; in 8 cases the DMN
  stopped in a quantifier fold that read on past its threshold, which it no longer does. The scripts read only the reason
  of an error since then; before, a code that the quoted expression itself names
  could count as the reason.
- **Uniqueness compared with ALEF's own Java** (`UniciteitObjectCreatie`, a test
  model of ALEF, without edits): its own test case and 1001 other situations. In
  33 of them ALEF 14.10.1 reports two items without a name as the same name;
  uchar never does (an empty key does not collide). Otherwise 0 different.

- **A gate of its own**: `backends/operaton-dmn/test/check.sh` holds the golden
  and red replays above by name (`toka/cases` as an argument, with its refusals
  only counted), and 5 random cases per document against the reference
  interpreter, in about a minute. It is not part of `make gates`: a place there
  changes `scripts/`, the `Makefile`, `gates.yml` and the gate list, which are
  the maintainer's, and it adds docker and node to what the gate set needs.

- **A division in a condition** (RS ch. 5.6, 5.10, 5.11). The truth of a
  condition and what it deposits are two expressions over the same node. The
  second follows the reading order: a composite and a quantifier fold deposit up
  to the part or member that settles them, a filter for every member, a defaults
  group only for the default that decides. Refused (DMN-031): on a
  time-dependent member, where uchar reads every part; in the condition of a
  creation or an allocation. The check whether a member is the object itself
  (`IdentityCheck`) is lowered as well.

- **Dimensions** (RS ch. 5.8c). Before the lowering a dimensioned attribute
  becomes one attribute per cell, `vondstgewicht[najaar]`, so a cell is read,
  written, initialised and made by a creation as any attribute is, and has a
  decision and a trace of its own. A fold over dimensions lists its cells, the
  first selection outermost; its first and last go by position. The labels of
  an input cell are spelled as declared: uchar matches them without regard to
  capitals, here another spelling stops the evaluation.
- **The check of the input** is a decision of its own that goes first, so that
  a wrong input is reported as such and not by the rule that reads it.

- **Dates with a time, date construction and Easter** (RS ch. 3.8). An
  instant is a text of fixed length, `2026-03-15T06:30:00.000`, so that texts
  compare as the instants do. Steps and durations in hours to milliseconds,
  the time of day that a calendar step keeps, the borrow rule for whole days,
  `dateWith`, `dateTimeWith` and `easterSunday` are lowered. FEEL has the years
  1 to 9999; a date outside them stops the evaluation. For that reason
  `date-with-parts`, with a case in the year 12026, counts as a known deviation.
- **A value of another kind than the declared one**, or an enumeration value
  that is not declared, stops the evaluation, as it does in uchar. Before, such
  an input was read as empty.

- **Steps and counts in days of a declared kind** (RS ch. 3.8), such as "3
  working days later". The condition of the kind is asked of each day, in blocks
  of 31 and then 366 days, until the day is found; 40000 days in a row without
  one stop the evaluation (EF-009). A walk that ends so takes about a second on
  both engines (single runs). Limits of this backend, which stop the evaluation:
  a step of more than 40000 days of the kind, and a count over more than 200000
  calendar days. Refused: a count between two instants, and a kind whose
  condition divides.

- **A value that reads the same value of the previous object** (RS ch. 6.2, the
  instance-ordered cycle), such as a permit extended by what was left of the
  one before it. DMN has no recursion between decisions, so the members that
  read each other share one decision, which evaluates them object by object
  along the chain; each still has a decision of its own with its rule and
  statute. Links that go round stop the evaluation (EF-033). Any other cycle is
  refused (DMN-035), and the backend judges that itself: the unit tests hold it
  on every `wf045-instance-cycle-*` of `corpus/negative`. A chain of 300 permits
  takes 3.2 s on Operaton and 0.6 s on the edge-rule-engine (single runs).

- **Recursive rule groups** (RS ch. 5.5), such as a watchman who recruits the
  next one. The creations that feed themselves, and what they read of each
  other, share one decision, which repeats them until a round adds nothing.
  What a round made stays as it was made. An object of generation 101 stops the
  evaluation (EF-015); objects from a creation outside the group do not count.
  Links have no such limit in uchar; here a group stops after 10000 rounds
  (DMN-LIMIT). 100 generations take 0.6 s on both engines, a line of 100
  objects with the 4950 links it inherits 7 to 8 s (single runs). Refused
  (DMN-007): a member inside the group that depends on itself in another way.
- **The verifier goes first.** The backend does not repeat its rules. A
  recursive group that negates what it makes (WF-046) is ill-formed and was
  refused with every other group; now it gives a DMN without a meaning.

- **Names** (`Let`, RS ch. 10.6). FEEL has no way to leave an expression from
  within, so a value or condition that reads a name is a record: its value, what
  it deposits, and the `Let` that it ends. Its operands are evaluated in the
  order of RS ch. 5.11, and none after the one that ends it. A name whose value
  can stop the evaluation is evaluated only where it is read. A name inside a
  whole period stays refused (DMN-027).
- **Powers** (RS ch. 2.2) with an exponent that is a literal, whole or a number
  of halves: exact, and a root is rounded once from the exact square. An
  irrational root without a rounding stops the evaluation (EF-045). A root that
  needs more than 34 digits under way does so too (DMN-LIMIT).
- **A count over a union of sets**, **a value read on a date** (`TemporalRead`),
  a listed sum with a fallback, and an **unresolved part of the source**, which
  stops the evaluation only where it is reached (EF-019).
- **Names in the input** are compared as uchar compares them, without regard to
  case and white space. A decision `given` holds the input in the declared
  spelling, and every other decision reads that. A name given twice in two
  spellings stops the evaluation.

- **Totals over time** (RS ch. 3.6): the total per member of a set, and the
  subject's own total of a timeline from the input, for which the case gives the
  value of the period that holds the evaluation date. A rate is integrated by
  the units that the document declares, and by the calendar between days and
  months; a period is measured on its own grid, a **fixed start point** (ch. 3.2)
  included. Refused (DMN-029): a document without one unit for the grid.
- **The time-proportional part** (RS ch. 3.7) and a day count on a grid with a
  fixed start. A condition that holds without an end stops the evaluation
  (DMN-LIMIT). A start point per object is refused only where a member on such a
  timeline is decided or totalled (DMN-006).
- **Relations**: a reciprocal one, and a role name that two relations share. A
  key of the input that can mean two roles stops the evaluation (EF-001), and so
  do two keys for one role. A creation of links in a reciprocal relation stays
  refused (DMN-014).
- **The state of a consistency rule** as a condition (`Regelversie`), and the
  exceptions of an inherited default whose base a subtype replaces (RS ch. 7.10).

- **Lists, records and constructor values** (RS ch. 9 to 11): `Match`, also over
  an enumeration, `Fold`, `MapList`, `FilterList`, functions, and structural
  equality. A list is a FEEL list, a record a context, a constructor value a
  context with its tag and its payload. The names in them are folded and the
  numbers in them are the one text that a number has between decisions, so that
  equal values are equal in FEEL. A fold is a FEEL loop that reads its previous
  step. The input check follows the declaration into every element and field.
  Refused (DMN-012): such a value over time or in a cell, which no executor
  carries.
- **The text of a value** in a text (RS ch. 1.2): a number in the decimals that
  the precision bound of ch. 2.3 gives, computed by the generator. Refused
  (DMN-018): a part of another shape than a read, a literal, a rounding, a sum, a
  product or a quotient.

- **A document that infers nothing from an empty value** (`inferFromEmpty: false`,
  RS ch. 1.5). A value and a condition are evaluated to a record with a mark: it
  read an open value, or it faults. So a condition has the three outcomes of
  Kleene's table, and a part that is read provisionally can drop its fault, which
  an `assert` cannot. A row of the outcome has a field `o`, true where the member
  is open; an input member that no rule writes has no row, so whether it is open
  follows from the case and the declaration. Refused (DMN-001): the forms that ch.
  1.5 leaves undefined, and creations, which it does define.
- **Found by the random cases and by the documents written for them**, in ordinary
  documents as well: two rules that give one fraction in two spellings (1/3 and
  2/6) are no conflict; an empty dividend makes a quotient 0 also where the
  divisor is a name that has no value; an initialisation keeps its exceptions; an
  inherited initialisation stays above the one of the subtype (ch. 7.10); a
  rounded root of a name is one step.

State of the goal that all goldens and red cases play: all 80 red cases do, and
all goldens with cases but one. That one, `date-with-parts`, has a case in the
year 12026, and FEEL has no date after the year 9999.

- **ALEF models with an enumeration, a dimension or a time of day** (`frontends/alef-smi/`)
  are translated. The export refers to the dimension of an attribute by a node it
  does not hold, so in a model with several dimensions the user tells which one it
  is. ALEF's test model ALEF4844 (a dimension over an enumeration) gives in all 25
  situations what ALEF's own Java gives, on both engines. A time of day has not
  been compared with ALEF: none of the exported models has one.

- **Decision tables of ALEF** become the rules that ALEF itself makes of them, one
  per row and conclusion. ALEF's own test model of a table (`ALEF3183`: equality and
  `n.v.t.`) gives in all 18 situations what ALEF's own Java gives, on both engines.
  A list in a cell, `leeg` and a characteristic follow ALEF's source and were checked
  with an own model only. Hierarchical tables are refused.

- **Extensions of an object type and parameter sets of ALEF.** An extension adds its
  members to the object type. A parameter set becomes the parameters of a case, since a
  uchar model holds no values. None of the exported models lets these be compared with
  ALEF's own Java, but for one value of text.
- **Rules on a role, and facts created over one-to-one relations.** The RegelSpraak frontend
  refused a fact creation over relations that are one to one at both ends, because no side
  holds the link; the wire names the relation and the role, so it now writes them. The
  interpreter, both branches of the Drools backend and the DMN play it. In a rule of ALEF on
  a role, the importer writes the membership of the role as a condition. A model from
  practice (not in this repository) gives on both engines the expected values of all its 28
  test cases, and in 1000 random situations what ALEF's own Java gives; in 200 more with
  empty addresses 16 differ, all because two empty texts are equal in ALEF and not in uchar.
- **The validity of a rule from ALEF** is read from its dates. The importer took ALEF's
  text before, which leaves out a date inside a year, so such a rule held too long.
