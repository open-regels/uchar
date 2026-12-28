# operaton-dmn-links-and-uniqueness: links that a rule lays and keys that occur once, on Operaton

Goal: a creation of facts (RUNTIME-SEMANTICS ch. 5.5) and a uniqueness rule
(ch. 5.9) of the IR run on Operaton 2.1.5 and the edge-rule-engine through
`backends/operaton-dmn/`, and the outcome shows the links with their rule.

Acceptance (prototype stage, not yet a gate):
- The golden, red and TOKA cases with either form give their expected outcome
  on both engines, or are refused for another form.
- `test/golden/links-and-unique-keys` (two versions, a guard on either object,
  a link to a made object, a scope, a key of two parts, a key over time) and
  `test/red/second-filler-that-nothing-reads` (EF-017) hold.
- `test/differential.py` compares every link too, and finds no difference with
  the end state of the reference interpreter on random cases.
- The model `UniciteitObjectCreatie` of an ALEF export gives, on random input,
  what the Java that ALEF generates gives, or the difference is explained.

May touch: `backends/operaton-dmn/`, the state in
`spec/proposals/OPERATON-DMN.md` §5, this card.

Out of scope: changes to the protected paths; links in a recursive group, a
reciprocal fact type, dimensions, extensions of an object type; a gate in
`make gates`.

Builds on the card `operaton-dmn-object-creation`.
