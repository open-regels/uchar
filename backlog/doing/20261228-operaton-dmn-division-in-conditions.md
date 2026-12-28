# operaton-dmn-division-in-conditions: a condition that divides, on Operaton

Goal: a condition with a division in it runs on Operaton 2.1.5 and the
edge-rule-engine through `backends/operaton-dmn/`, with the facts on the §9.5
channel that RUNTIME-SEMANTICS ch. 5.6, 5.10 and 5.11 give: those of the parts
the evaluation reaches, and no others.

Acceptance:
- The goldens refused with DMN-031 give their expected outcome on both
  engines, or are refused for another form.
- `test/golden/divisions-that-a-condition-reaches` holds: the four counting
  quantifiers, the order of the members, an initialisation, a consistency and
  the fallback of a sum.
- `test/differential.py` finds no difference with the reference interpreter.

May touch: `backends/operaton-dmn/`, the state in
`spec/proposals/OPERATON-DMN.md` §5, this card.

Out of scope: such a condition on a time-dependent member, of a creation or of
an allocation; changes to the protected paths.

Builds on the card `operaton-dmn-gate`.
