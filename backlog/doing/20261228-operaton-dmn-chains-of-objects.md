# operaton-dmn-chains-of-objects: a value that reads the same value of the previous object, on Operaton

Goal: a document with an instance-ordered cycle (IR-SPEC ch. 5.3,
RUNTIME-SEMANTICS ch. 6.2) runs on Operaton 2.1.5 and the edge-rule-engine
through `backends/operaton-dmn/`.

Acceptance:
- The goldens and the red case refused for a member that depends on itself
  (DMN-035) give their expected outcome on both engines; links that go round
  stop the evaluation with EF-033.
- `test/golden/a-chain-that-branches` holds a chain with two successors of one
  object, a subtype, and a satellite without an owner.
- Every other cycle is still refused: a unit test holds it on each
  `corpus/negative/wf045-instance-cycle-*`.
- `test/differential.py` finds no difference with the reference interpreter.

May touch: `backends/operaton-dmn/`, the state in
`spec/proposals/OPERATON-DMN.md` §5, this card.

Out of scope: recursive rule groups (DMN-007); changes to the protected paths.

Builds on the card `operaton-dmn-day-kind-steps`.
