# operaton-dmn-day-kind-steps: steps and counts in declared day kinds, on Operaton

Goal: a document that steps or counts in days of a declared kind ("3 working
days later") runs on Operaton 2.1.5 and the edge-rule-engine through
`backends/operaton-dmn/`, as RUNTIME-SEMANTICS ch. 3.8 defines it.

Acceptance:
- The goldens and red cases refused for these forms (DMN-025) give their
  expected outcome on both engines, or are refused for another form.
- `test/golden/steps-in-day-kinds` holds both directions, a fraction, zero and
  empty counts, an instant, and a day found on day 40000;
  `test/red/day-kind-one-day-beyond-reach` holds EF-009 for day 40001.
- A quantifier fold stops at the member that settles it, in the order of
  ch. 5.7a, made and linked members included: `jutterswet-werfkeur` plays and
  `test/golden/a-filter-and-the-order-of-the-members` holds it with a filter.
- `test/differential.py` finds no difference with the reference interpreter.

May touch: `backends/operaton-dmn/`, the state in
`spec/proposals/OPERATON-DMN.md` §5, this card.

Out of scope: a count of days of a kind between two instants; a kind whose
condition divides; changes to the protected paths.

Builds on the card `operaton-dmn-date-times`.
