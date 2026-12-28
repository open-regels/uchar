# operaton-dmn-open-input: documents with inferFromEmpty: false on Operaton

Goal: a document that infers nothing from an empty value (RUNTIME-SEMANTICS
ch. 1.5) runs on Operaton 2.1.5 and the edge-rule-engine through
`backends/operaton-dmn/`, and its result says which members are open. With it every
red case plays, and every golden but `date-with-parts`.

Acceptance:
- The 18 goldens and 5 red documents with `inferFromEmpty: false` give their
  expected outcome on both engines, and so do the witnesses under
  `ref/test/fixtures/strict-empty/` without a creation.
- `test/golden/what-is-not-stated-is-open` holds what the corpus has not: deposits
  that an open value drops, an open range with a deposit, two initialisations.
- `test/golden/initialisations-and-names-over-nothing` holds the same rules in an
  ordinary document, which this backend answered wrongly in places.
- `test/red/a-statement-about-no-member` and `test/red/a-filter-that-cannot-be-read`
  hold the check of the input and a fault that is not dropped.
- `test/differential.py` leaves members and roles unstated or states them empty,
  compares what is open, and finds no difference with the reference interpreter.

May touch: `backends/operaton-dmn/`, the state in
`spec/proposals/OPERATON-DMN.md` §5, this card.

Out of scope: creations in such a document; the forms ch. 1.5 leaves undefined;
changes to the protected paths.

Builds on the card `operaton-dmn-lists-and-structures`.
