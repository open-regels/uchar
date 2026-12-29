# alef-extensions-parameter-sets: extensions of an object type and parameter sets from ALEF

Goal: an ALEF model with an extension of an object type (*objectextensie*) or with
parameter sets goes through `frontends/alef-smi/` to a DMN and to the parameter values
of a case. A rule whose validity starts or ends inside a year keeps those dates.

Acceptance:
- `frontends/alef-smi/test/plekhuur` (own material) has two extensions, two parameter
  sets with each datatype, and rules that change on 1 July. Its source and parameters
  are held by the unit tests, and its cases on both sides of each change give the
  expected values, written by hand, in the reference interpreter and on both engines.
- A value that does not fit its datatype, and an extension of an object type that is
  not in the chosen models, are refused by name.
- The DMN of the ALEF models that were compared with ALEF's Java does not change.

May touch: `frontends/alef-smi/`, the state in `spec/proposals/OPERATON-DMN.md` §5, this
card.

Out of scope: day kinds and timelines of one's own; changes to the backend, the
RegelSpraak frontend and the protected paths.

Builds on the card `alef-decision-tables`.
