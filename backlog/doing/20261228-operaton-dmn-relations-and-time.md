# operaton-dmn-relations-and-time: totals, parts of a period and relations both ways, on Operaton

Goal: a document with one of these forms runs on Operaton 2.1.5 and the
edge-rule-engine through `backends/operaton-dmn/`: a total of a timeline from
the input or per member of a set (RUNTIME-SEMANTICS ch. 3.6), the
time-proportional part (ch. 3.7), a grid with a fixed start (ch. 3.2), a
reciprocal relation, a role name that two relations share, the state of a
consistency rule as a condition (ch. 5.6), and the exceptions of an inherited
default whose base is replaced (ch. 7.10).

Acceptance:
- The goldens and red cases refused for these forms give their expected outcome
  on both engines.
- `test/golden/a-rate-per-every-unit-of-time` holds every pair of a grid and a
  unit of time, and `test/red/one-role-under-two-keys` the check of the input.
- `test/differential.py` makes random cases for these forms and finds no
  difference with the reference interpreter.

May touch: `backends/operaton-dmn/`, the state in
`spec/proposals/OPERATON-DMN.md` §5, this card.

Out of scope: a start point per object; a creation in a reciprocal relation;
changes to the protected paths.

Builds on the card `operaton-dmn-value-forms`.
