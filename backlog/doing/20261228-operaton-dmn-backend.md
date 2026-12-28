# operaton-dmn-backend: lower uchar IR to DMN 1.3 for Operaton 2.1.5

Goal: a backend `backends/operaton-dmn/` that lowers a `uchar-ir-v1`
document to DMN 1.3 in Operaton 2.1.5's dialect (feel-scala FEEL), so
that Operaton, and every engine that evaluates DMN as Operaton does (the
TypeScript edge-rule-engine of open-regels), executes rules written in
any uchar source language. Every decision carries the rule name, the
source reference and the `statuteAnnotations` of the IR, so a result can
be traced back to the RegelSpraak rule and the legal article. A
construct the backend cannot lower is refused with a code from its own
register, never approximated.

The design note is `spec/proposals/OPERATON-DMN.md`: construct
inventory (phase 1), the lowering per construct, and the result of the
design spike. The spike's prototype is `backends/operaton-dmn/spike/`.

Acceptance (prototype stage, not yet a gate):
- `spec/proposals/OPERATON-DMN.md` gives, per IR construct, the verdict
  supported / lowered (how) / refused (code), and is checked against the
  constructs used by the target models listed there.
- A spike prototype lowers 2–3 golden cases that use prioritized
  defaults and timelines; the generated `.dmn` deploys on Operaton 2.1.5
  and evaluates to the case's `expected` on Operaton and on the
  edge-rule-engine.

May touch: `backends/operaton-dmn/`, `spec/proposals/OPERATON-DMN.md`,
this card.

Out of scope: changes to the protected paths (spec, schema, verifier,
scripts, Makefile, gates.yml); a gate in `make gates` (proposed later,
in the Result); the RegelSpraak frontend; the toolchain CLI command.
