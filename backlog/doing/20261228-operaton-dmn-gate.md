# operaton-dmn-gate: one command that holds the Operaton DMN backend

Goal: a change that breaks `backends/operaton-dmn/`, or a corpus change it
does not follow, is found by one command and by name.

Acceptance:
- `backends/operaton-dmn/test/check.sh` is one command, brings its own
  Operaton 2.1.5 and the edge-rule-engine at a pinned version, leaves no
  container behind, and exits non-zero on any miss or missing tool.
- Every golden and red document with cases plays or stands in
  `test/not-played.txt` with its code; a difference in either direction fails.
- `test/check.sh toka/cases` plays the parity zone too. Its refusals are only
  counted: gate 1 keeps that material, names included, out of `backends/`.
- Random cases are compared with the reference interpreter.
- A wrong expected value, an altered input, a stale or missing line of the
  list and a defect put into the lowering are each reported.

May touch: `backends/operaton-dmn/`, the state in
`spec/proposals/OPERATON-DMN.md` §5, this card.

Out of scope: a place in `make gates` (protected paths; a proposal for the
maintainer).

Builds on the card `operaton-dmn-links-and-uniqueness`.
