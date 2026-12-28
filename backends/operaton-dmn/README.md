# backends/operaton-dmn — uchar IR to DMN 1.3 for Operaton

Lowers a `uchar-ir-v1` document to a DMN 1.3 model of FEEL literal expressions, in the dialect of Operaton 2.1.5
(feel-scala). The edge-rule-engine of open-regels evaluates the same model. Design, limits and measurements:
`spec/proposals/OPERATON-DMN.md`. Not a gate yet.

    mvn -q package
    java -jar target/uchar-operaton-dmn-backend-0-SNAPSHOT-shaded.jar ir.json > model.dmn

From code: `OperatonDmn.of(document)` gives the DMN and a manifest that says what each decision decides. A form the
backend does not lower raises a `Refusal` with a code of `DmnCode` and gives no DMN; the command line then exits with 2.

A document must have passed the verifier (`spec/verifier`) first. The backend does not repeat its rules: an ill-formed
document, such as a recursive group that negates what it makes (WF-046), can give a DMN without a meaning.

## The model

- **Input**: the `input` of a `uchar-case-v0` document as the JSON variables `instances` and `parameters`, and the
  text `asOfDate`.
- **Output**: the decision `outcome`, with one list of rows per derived member. A row has the object (`id`), the value
  (`w`, a number as text; `t`, the periods of a value over time), the rule that decided (`r`) and its statute
  annotations (`s`; per period in `why`). In a document with `inferFromEmpty: false` a row says as well whether the
  member is open (`o`); an input member that no rule writes has no row, and is open where the case and its declaration
  say nothing about it (ch. 1.5). A creation gives the objects it made, each in the form of an object of the
  input with its own `label`, the object it was made for (`of`) and the rule (`r`, `s`). A creation of facts gives the
  links it laid: the relation (`f`), the two objects (`of`, `to`) and the rule. A broken consistency or uniqueness rule
  gives the rule, the object and the code (`rule`, `id`, `ch`).
- **Errors**: a fault of RUNTIME-SEMANTICS ch. 5.7b, a defect of the input and a number beyond the 34 digits of FEEL
  (`DMN-LIMIT`) stop the evaluation, by `assert`. The edge-rule-engine reports the code; Operaton's REST answer says
  only that the evaluation failed.

The classes work on the JSON of the wire, as `backends/clingo` does. They do not use the loader of `backends/drools`,
whose records keep an older shape of the document.

## Tests

`test/check.sh` is the gate of this backend: one command, about a minute. It builds, starts an
Operaton in docker for itself and removes it, installs the edge-rule-engine at the version of `test/engine`, and holds:

- every case plays with its expected outcome on both engines, or its document stands in `test/not-played.txt` with the
  code of its refusal. A document that starts or stops playing, or is refused with another code, fails by name;
- random cases give the end state of the reference interpreter;
- a wrong expected value and an altered input are reported.

A folder given as an argument is played and compared as well; what is refused there is counted, not held by name.

A change that makes a document play takes its line out of `test/not-played.txt`; a new golden that is refused gets one.

The parts run on their own as well. `mvn package` runs the unit tests, and a replay needs an engine that runs:

    BACKEND=target/uchar-operaton-dmn-backend-0-SNAPSHOT-shaded.jar \
    EDGE_ENGINE=<directory with node_modules/@open-regels/edge-rule-engine> \
    OPERATON=http://127.0.0.1:8095/engine-rest \
    python3 test/replay.py --refused ../../corpus/golden

It takes any folder of cases: `corpus/golden`, `corpus/red`, `example`, `test/golden` and `test/red`, or another zone.

`test/differential.py` takes the same settings and goes further than the written cases: it makes random cases for each
document, and compares the whole end state (RUNTIME-SEMANTICS ch. 5.12a) with that of the reference interpreter.
