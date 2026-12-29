# alef-decision-tables: decision tables from ALEF

Goal: an ALEF model with a decision table (*beslistabel*) goes through
`frontends/alef-smi/` to a DMN for Operaton 2.1.5 and the edge-rule-engine, with the
meaning ALEF gives the table: one rule per row and conclusion.

Acceptance:
- `frontends/alef-smi/test/tenttarief` (own material) has a table with two versions, a
  list in a cell, `n.v.t.`, `leeg`, and `waar` and `onwaar` for a condition and a
  conclusion. Its source is held by the unit tests, and its cases give the expected
  values, written by hand, in the reference interpreter and on both engines.
- What the importer does not translate in a table is refused by name.
- ALEF's own test model of a table gives the results of ALEF's generated Java. That
  comparison stays outside the repository, with the material of ALEF.

May touch: `frontends/alef-smi/`, the state in `spec/proposals/OPERATON-DMN.md` §5, this
card.

Out of scope: hierarchical decision tables, parameter sets, extensions of an object type;
changes to the backend, the RegelSpraak frontend and the protected paths.

Builds on the card `alef-enumerations-dimensions-times`.
