# operaton-dmn-object-creation: objects that a rule makes, on Operaton

Goal: an object creation of the IR (RUNTIME-SEMANTICS ch. 5.5) runs on
Operaton 2.1.5 and the edge-rule-engine through `backends/operaton-dmn/`, and
the outcome shows the made objects with the rule that made them.

Acceptance (prototype stage, not yet a gate):
- The golden, red and TOKA cases with an object creation give their expected
  outcome on both engines, or are refused for another form.
- `test/golden/objects-made-for-made-objects` (a creation for a made object,
  versions, the one-to-one guard) and `test/red/made-value-does-not-fit` hold.
- `test/differential.py` finds no difference with the end state of the reference
  interpreter on random cases, and does find one with `--control`.
- The model `aggregatieObjectCreatie` of an ALEF export gives, on random input,
  what the Java that ALEF generates gives.

May touch: `backends/operaton-dmn/`, the sentence on creation in
`frontends/alef-smi/README.md`, the state in `spec/proposals/OPERATON-DMN.md`
§5, this card.

Out of scope: changes to the protected paths, so also to the reference
interpreter; recursive creation, creation of facts, uniqueness, dimensions; a
gate in `make gates`.

Builds on the card `alef-allocation`.
