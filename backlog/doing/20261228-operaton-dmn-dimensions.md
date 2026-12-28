# operaton-dmn-dimensions: dimensioned attributes, on Operaton

Goal: a document with dimensioned attributes runs on Operaton 2.1.5 and the
edge-rule-engine through `backends/operaton-dmn/`, as RUNTIME-SEMANTICS
ch. 5.8c reads, writes and folds cells.

Acceptance:
- The eight goldens refused for their dimensions, and the three red cases of a
  cell input (EF-004, EF-034, EF-035), give their expected outcome on both
  engines. `jutterswet-vormenkabinet` stays refused for its start point.
- `test/golden/cells-of-two-dimensions` holds: the first, the last and the
  filled count over two dimensions, and the order of the selections.
- `test/differential.py` fills cells and finds no difference with the
  reference interpreter.

May touch: `backends/operaton-dmn/`, the state in
`spec/proposals/OPERATON-DMN.md` §5, this card.

Out of scope: changes to the protected paths.

Builds on the card `operaton-dmn-division-in-conditions`.
