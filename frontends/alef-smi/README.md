# frontends/alef-smi — an ALEF model as RegelSpraak for uchar

Reads the SMI export of ALEF (`smiVersion` 1.0, seen from ALEF 14.10.1) and writes a RegelSpraak source that
`frontends/regelspraak` accepts. The IR it leads to carries the names of ALEF, and every result can be traced to the
rule in ALEF and its legal source. Not a gate yet.

## From ALEF to an answer

1. **Export.** In ALEF, make a report (devkit `alef-smi`) that holds the object model and the rules. Rebuild its
   solution, click the report, choose ALEF > IVO Export and save the file as `smi.json`.
2. **Translate**, from the root of this repository. JDK 21+ and Maven are needed; the first run builds what is missing.

       frontends/alef-smi/alef2dmn.sh smi.json out --kenmerk betaling.renteplichtig=dag

   The export does not say whether a characteristic (*kenmerk*) changes over time. If the model has time in it, the
   command stops and lists the characteristics; give each its period (`dag`, `week`, `maand`, `kwartaal`, `jaar`) or
   `geen`. `out` then holds:

   | File | What it is |
   |---|---|
   | `source.rgs` | the rules in uchar's RegelSpraak, to read beside ALEF |
   | `ir.json` | the uchar IR, with the names of ALEF |
   | `names.json` | the id in ALEF of each rule |
   | `model.dmn` | the DMN for Operaton 2.1.5 and the edge-rule-engine |

3. **Write a case**: the objects, their attributes and the parameters, as in `test/afdracht/case1.json`. The export has
   no test cases. A percentage is written as in ALEF: 3 for 3%.
4. **Run and trace.** Start an Operaton for it, and install the edge-rule-engine in a directory of its own:

       docker run -d --name operaton-trial -p 127.0.0.1:8095:8080 operaton/operaton:2.1.5
       npm install --prefix edge @open-regels/edge-rule-engine
       OPERATON=http://127.0.0.1:8095/engine-rest EDGE_ENGINE=edge \
         python3 backends/operaton-dmn/trace.py out/model.dmn case.json out/names.json

   Each value is printed with its period, the rule that gave it, the legal source and the id in ALEF:

       A1: aantal dagen dat rente loopt (Afdracht)
         18  from 2028-02-01 to 2028-03-01  <- rule 'dagen in een gebroken maand'
         30  from 2028-03-01 to 2028-04-01  <- rule 'dagen in een hele maand'

       A1: verzuimrente (Afdracht)
         52  <- rule 'verzuimrente'; Jutterswet art. 13

## What it translates

ALEF exports the text of a rule with marks for its forms and references. The translation works on those marks, not by
searching the text:

- an object type is capitalised, and "de vervaldatum van de betaling" becomes "zijn vervaldatum";
- a name with a keyword in it is joined with hyphens in the source; the IR gets the name of ALEF back;
- a percentage per unit of time (`%/jr`) becomes a number per unit of time, divided by 100 where it is used;
- the day kind `schrikkeldag`, which ALEF has built in, is written out;
- a *Bronverwijzing* on a rule becomes a `// Bron:` line above it.

**Everything else is refused by name**, and nothing is written: fact types, dimensions, enumerations, extensions of an
object type, timelines of one's own, parameter sets, decision tables, times of day and units other than €, dg, wk, mnd,
kw and jr. They follow when there is an export to check them against. The form of a *Bronverwijzing* was read from
ALEF's generator, not yet from an export.

## Tests

`mvn package` runs the unit tests on `test/afdracht`, own material in the shape of an export. The chain is checked by
running it on that directory as above.
