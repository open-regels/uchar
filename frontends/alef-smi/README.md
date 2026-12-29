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
   `geen`.

   Nor does the export say which dimension an attribute has. With one dimension in the model that is clear; with more,
   the command stops and asks for them, in the order of ALEF: `--dimensie getijpost.vondsten=telling,seizoen`.

   An export with several models needs `--model <name>` for each model to take, as in `--model strand.kustpost`. ALEF
   allows several rules for one attribute, each for its own year, where uchar allows one allocation per attribute:
   `--rekenjaar 2026` leaves out the rule versions that hold in no part of that year and lists them in `names.json`.
   The DMN is then for that year only: in another year the rules that were left out are missing, without a warning.

   `out` then holds:

   | File | What it is |
   |---|---|
   | `source.rgs` | the rules in uchar's RegelSpraak, to read beside ALEF |
   | `ir.json` | the uchar IR, with the names of ALEF |
   | `names.json` | the id in ALEF of each rule, and what `--rekenjaar` left out |
   | `parameters.json` | only for a model with parameter sets: per set its period and its values, as a case wants them |
   | `model.dmn` | the DMN for Operaton 2.1.5 and the edge-rule-engine |

3. **Write a case**: the objects, their attributes and the parameters, as in `test/afdracht/case1.json`. The export has
   no test cases. A percentage is written as in ALEF: 3 for 3%. uchar has no parameter values in a model, so copy the
   `parameters` of the set in `parameters.json` whose period holds the `asOfDate`. For a parameter that changes over time,
   join the timelines of the sets.
4. **Run and trace.** Start an Operaton for it, and install the edge-rule-engine in a directory of its own:

       docker run -d --name operaton-trial -p 127.0.0.1:8095:8080 operaton/operaton:2.1.5
       npm install --prefix edge @open-regels/edge-rule-engine
       OPERATON=http://127.0.0.1:8095/engine-rest EDGE_ENGINE="$PWD/edge" \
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
- a name with a keyword in it, or with a capital behind its first word (`code VK`), is joined with hyphens in the
  source; the IR gets the name of ALEF back;
- a percentage per unit of time (`%/jr`) becomes a number per unit of time, divided by 100 where it is used;
- the day kind `schrikkeldag`, which ALEF has built in, is written out;
- a *Bronverwijzing* on a rule becomes a `// Bron:` line above it;
- a fact type gets its cardinality from the roles, and a plural that ALEF derives is read from the text of the rules;
- a domain that is an enumeration, and a dimension with its labels, become declarations of uchar;
- a *Tijdstip* of ALEF becomes a date with a time in milliseconds, and a literal like `8:30:00.0` is written out;
- an extension of an object type adds its members to that object type;
- a rule is valid for the dates in the export. ALEF's text beside them names whole years only: a rule from 1 July has the
  text `altijd`;
- a decision table (*beslistabel*) becomes the rules that ALEF itself makes of it, one per row and conclusion, named
  `<table> rij 2, conclusie 1` (with `versie 2` in between if the table has more versions). A list in a cell is an "at least
  one of", `n.v.t.` leaves the condition out, `leeg` asks whether there is a value, and `onwaar` negates a characteristic
  or gives no rule. The number of the conclusion is that of its column; ALEF counts it otherwise. `names.json` leads to
  the row;
- a rule on a role, "de maat van een jutter met maat is …", becomes a rule on the maat itself, with "hij is een maat" as its
  first condition; without it the rule would hold for a hulp who is nobody's maat. It is refused where one maat can have
  several of these jutters;
- a condition over two relations in such a rule, "de pacht van de jutter met maat heeft geen melding", becomes a
  characteristic of the jutter with a rule of its own, named `voorwaarde 1 bij <rule>`. These rules are uchar's, not ALEF's;
- a creation of facts keeps ALEF's words but for one article, also over relations that are one to one;
- a bundle of rule groups holds no rules and is skipped;
- an allocation (*verdeling*) gets the lines uchar expects, with the source of the undivided rest written out.

**Everything else is refused by name**, and nothing is written: timelines and day kinds of one's own, hierarchical decision tables, `onwaar` under a condition of a table that is a comparison, a count over a dimension (`het aantal voorkomens van`) and a date in hours, minutes or
seconds. uchar itself has no counterpart for:

- an allocation in equal shares with a maximum (WF-025);
- an allocation in the order of more than one attribute (`en daarbinnen op volgorde van`);
- rounding with a half towards zero (`met half richting nul`);
- a time in parts of a millisecond;
- an aggregation over one dimension of an attribute that has two (its frontend stops at it);
- a creation of an object without values, and a consistency rule over two steps of one relation (its frontend stops at
  them).

**Known difference with ALEF:** two texts that are both empty are equal in ALEF; in uchar `gelijk aan` does not hold for them.
Give such an attribute a value in a case.

A creation of objects is translated; the trace shows each made object with the rule that made it.

## Tests

`mvn package` runs the unit tests on the directories in `test`, own material in the shape of an export. The
chain is checked by running it on those directories as above; `kustpost` needs `--model strand.kustpost --rekenjaar 2026`,
and `getijpost` needs `--dimensie getijpost.vondsten=telling,seizoen --dimensie getijpost.bezoekers=seizoen`.
