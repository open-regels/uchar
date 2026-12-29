# alef-one-to-one-links: facts created over one-to-one relations, and rules on a role from ALEF

Goal: an ALEF model that derives partners from a shared contract (all relations one to
one, rules on "de maat van een jutter met maat") goes through `frontends/alef-smi/` to
a DMN.

Acceptance:
- The RegelSpraak frontend emits a fact creation over relations that are one to one at both
  ends where the relations and roles are uniquely derivable (WF-028), and still refuses it
  where they are not. Every golden re-emits byte-identically.
- The Drools backend plays the emitted form or refuses it by code; it never links wrongly.
- `frontends/alef-smi/test/strandmaat` (own material) has a rule on a role, a condition over
  two relations and a fact creation. Its source is held by the unit tests; its cases, with
  expectations written by hand, pass in the reference interpreter and on both engines.
- A rule on a role holds only for an object that has the role, and is refused where the
  way back is not single.
- The DMN of the ALEF models that were compared with ALEF's Java does not change.

May touch: `frontends/regelspraak/` (the fact creation and its test), `frontends/alef-smi/`,
the state in `spec/proposals/OPERATON-DMN.md` §5, this card.

Out of scope: the protected paths; the Drools and DMN backends.

Builds on the card `alef-extensions-parameter-sets`.
