# alef-enumerations-dimensions-times: enumerations, dimensions and times of day from ALEF

Goal: an ALEF model with an enumeration, a dimension or a time of day goes through
`frontends/alef-smi/` to a DMN for Operaton 2.1.5 and the edge-rule-engine.

Acceptance:
- `frontends/alef-smi/test/getijpost` (own material) has the three forms; its source is
  held by the unit tests, and its case gives the expected values, written by hand, in the
  reference interpreter and on both engines.
- What the export does not tell (which dimension an attribute has) is asked for, and what
  uchar cannot say is refused by name.
- ALEF's own test model of a dimension gives the results of ALEF's generated Java. That
  comparison stays outside the repository, with the material of ALEF.

May touch: `frontends/alef-smi/`, the state in `spec/proposals/OPERATON-DMN.md` §5, this
card.

Out of scope: decision tables, parameter sets, extensions of an object type; changes to
the backend and to the protected paths.

Builds on the card `operaton-dmn-open-input`.
