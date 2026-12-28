# alef-smi-frontend: an ALEF model from its SMI export to uchar

Goal: a frontend `frontends/alef-smi/` that turns the SMI JSON export of
ALEF into RegelSpraak for uchar's own frontend, so an ALEF model reaches
the uchar IR and from there every backend, without editing by hand. Names,
rule ids and legal sources of ALEF are kept, so a result leads back to the
rule in ALEF. With a how-to from ALEF to a traced answer on Operaton 2.1.5
and the edge-rule-engine.

Acceptance (prototype stage, not yet a gate):
- `mvn package` in `frontends/alef-smi` is green.
- `alef2dmn.sh` turns `test/afdracht/smi.json` into a DMN that gives the
  expected values of `case1.json` on both engines.
- An export made by ALEF itself does the same for the expected values of its
  own test in ALEF (`Renteplichtig`, kept outside this repository).
- What is not translated is refused by name.

May touch: `frontends/alef-smi/`, `backends/operaton-dmn/trace.py`, this card.

Out of scope: changes to the protected paths; the RegelSpraak frontend; a
gate in `make gates`; ALEF's test cases, which the export leaves out.

Builds on the card `operaton-dmn-backend`.
