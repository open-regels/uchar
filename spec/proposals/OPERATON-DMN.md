# Operaton DMN backend: construct inventory and lowering design

Status: working note of the card `operaton-dmn-backend`
(`backlog/new/20261228-operaton-dmn-backend.md`). Phase 1 (inventory) is
filled in; the lowering design is a hypothesis for the design spike and
is settled only by prototypes on golden cases.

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

## 3. Lowering hypotheses for the spike

1. Model shape: one DMN decision per derived member per object type,
   ordered by the dependency graph; instances as a list of FEEL
   contexts per object type; roles as lists of labels; the case input
   (`uchar-case-v0`) mapped to that shape by a generated input adapter.
2. Helpers: the empty-aware arithmetic and comparisons, Kleene
   three-valued logic (`{state, value}`) for `inferFromEmpty: false`,
   rounding, date arithmetic; as function entries of a context inside
   each literal expression (no BKMs on Operaton; contexts lose their
   functions between decisions).
3. Defaults: nested `if` per `PrioritizedDefaults` in priority order,
   exception groups reconciled first (RS ch. 7.9); conflicts as a value
   in the decision's channel output.
4. Timelines: a decision gathering the cut set (all change dates of the
   operands and parameters), the pointwise logic evaluated per period of
   it, the result in canonical form (maximal runs); temporal total,
   time-proportional part, day count and whole-period as their own
   lowering over the periods, never as a per-period loop alone.
5. Creation and allocation: allocation as a computation over the
   recipient list; object and fact creation refused at first (DMN mints
   no instances), with a register code.
6. Trace: per decision a parallel output with the deciding rule or
   default, its `statuteAnnotations` and the values read, shaped after
   the readings of RS ch. 5.12.

## 4. Open questions

- Does Operaton 2.1.5 accept a generated model of this shape and size
  (one large literal expression per timeline decision), and how fast?
- Which RegelSpraak model stands for the PRA, given that the PRA's DMN
  is hand-written?
- Settled: `Uitzondering op` / `Afwijking van` is uchar's dialect
  extension (`frontends/regelspraak/grammar/DIVERGENCES.md` §4).
  Official RegelSpraak v2.3.0 has no exception or priority construct, so
  models from ALEF reach `PrioritizedDefaults` only through
  initialisation. Defeasibility matters for Catala and the dialect, not
  for ALEF input; for ALEF the ordering in §1.5 holds even more.
- Can ALEF be run headless here (MPS home needed) to produce the SMI
  JSON and the Java service for the oracle comparison?
