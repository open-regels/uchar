# alef-allocation: divide an amount, from an ALEF model to Operaton

Goal: an allocation (*verdeling*) of an ALEF model reaches Operaton 2.1.5
and the edge-rule-engine. The backend `backends/operaton-dmn/` lowers
the allocations of the IR (RUNTIME-SEMANTICS ch. 4) and the validity
window of a form (ch. 8.2); the frontend `frontends/alef-smi/` translates
fact types with their roles, allocations and units of one's own, and takes
one model or one calculation year from an export.

Acceptance (prototype stage, not yet a gate):
- The golden, red and TOKA cases with an allocation give their expected
  outcome on both engines, or are refused for another form.
- `test/kustpost` gives the values of its case on both engines.
- An export made by ALEF itself gives, on random input, what the Java that
  ALEF generates gives; where the two languages differ, the difference is
  named in `spec/proposals/OPERATON-DMN.md` §5.
- An allocation of ALEF that uchar cannot say is refused by name.

May touch: `backends/operaton-dmn/`, `frontends/alef-smi/`, the state in
`spec/proposals/OPERATON-DMN.md` §5, this card.

Out of scope: changes to the protected paths, so also to what an
allocation in uchar can say; object creation, dimensions, enumerations,
decision tables and parameter sets of ALEF; a gate in `make gates`.

Builds on the cards `operaton-dmn-backend` and `alef-smi-frontend`.
