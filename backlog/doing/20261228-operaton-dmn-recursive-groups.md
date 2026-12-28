# operaton-dmn-recursive-groups: creations that feed themselves, on Operaton

Goal: a document with a recursive rule group (RUNTIME-SEMANTICS ch. 5.5) runs
on Operaton 2.1.5 and the edge-rule-engine through `backends/operaton-dmn/`.

Acceptance:
- The goldens and red cases refused for a recursive group (DMN-007) give their
  expected outcome on both engines; generation 101 stops with EF-015.
- `test/golden/a-creation-that-waits-for-links` holds creations of objects and
  of links that wait for each other, and a line of more than 100 steps;
  `test/golden/a-hundred-generations` and `test/red/one-generation-too-many`
  hold the budget for a first object that another creation made.
- `test/differential.py` finds no difference with the reference interpreter.

May touch: `backends/operaton-dmn/`, the state in
`spec/proposals/OPERATON-DMN.md` §5, this card.

Out of scope: repeating the rules of the verifier; changes to the protected
paths.

Builds on the card `operaton-dmn-chains-of-objects`.
