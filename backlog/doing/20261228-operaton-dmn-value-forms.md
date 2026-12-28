# operaton-dmn-value-forms: names, powers, unions and reads on a date, on Operaton

Goal: a document with one of these value forms runs on Operaton 2.1.5 and the
edge-rule-engine through `backends/operaton-dmn/`: a `Let` read at any place
(RUNTIME-SEMANTICS ch. 10.6), a power (ch. 2.2), a count over a union of sets,
a listed sum with a fallback, a `TemporalRead` (ch. 3.3), an `Unresolved` part.

Acceptance:
- The goldens and red cases refused for these forms give their expected outcome
  on both engines, and the two known deviations of a `Let` are gone.
- Names of the input are compared without regard to case and white space.
- `test/golden/a-name-read-inside-folds` and
  `test/golden/roots-under-every-rounding` hold the combinations that the corpus
  does not have.
- `test/differential.py` finds no difference with the reference interpreter.

May touch: `backends/operaton-dmn/`, the state in
`spec/proposals/OPERATON-DMN.md` §5, this card.

Out of scope: `Match`, lists and structures; a name inside a whole period;
changes to the protected paths.

Builds on the card `operaton-dmn-recursive-groups`.
