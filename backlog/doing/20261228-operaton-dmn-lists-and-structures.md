# operaton-dmn-lists-and-structures: lists, records, constructor values and text parts on Operaton

Goal: a document with a list, a record, a constructor value, a `Match`, a fold
over a list, a function (RUNTIME-SEMANTICS ch. 9 to 11) or a value inside a text
(ch. 1.2) runs on Operaton 2.1.5 and the edge-rule-engine through
`backends/operaton-dmn/`. Most of these forms come from Catala.

Acceptance:
- The goldens and red cases refused for these forms give their expected outcome
  on both engines.
- `test/golden/lists-records-and-constructors` holds the combinations the corpus
  has not: deposits inside a map and a filter, a record as accumulator, a name of
  a Let inside an arm and a filter, a made object that holds a list.
- `test/red/a-record-with-other-fields` and
  `test/red/a-constructor-that-is-not-declared` hold the check of the input.
- `test/differential.py` makes lists, records and constructor values and finds no
  difference with the reference interpreter.

May touch: `backends/operaton-dmn/`, the state in
`spec/proposals/OPERATON-DMN.md` §5, this card.

Out of scope: such a value over time or in a cell; changes to the protected paths.

Builds on the card `operaton-dmn-relations-and-time`.
