# operaton-dmn-date-times: dates with a time, date construction and Easter, on Operaton

Goal: a document with dates of millisecond precision, `dateWith`,
`dateTimeWith` or `easterSunday` runs on Operaton 2.1.5 and the
edge-rule-engine through `backends/operaton-dmn/`, as RUNTIME-SEMANTICS
ch. 3.8 defines them.

Acceptance:
- The goldens and red cases refused for these forms (DMN-012, DMN-026) give
  their expected outcome on both engines, or are refused for another form;
  `date-with-parts` is a known deviation for its year 12026.
- `test/golden/instants` holds the units below the day, the borrow rule both
  ways, the empty operands, the leap years and the rare Easter years.
- An input value of another kind than the declared one stops the evaluation:
  `test/red/input-of-another-kind`.
- `test/differential.py` fills instants and finds no difference with the
  reference interpreter.

May touch: `backends/operaton-dmn/`, the state in
`spec/proposals/OPERATON-DMN.md` §5, this card.

Out of scope: steps and durations in a declared day kind; years after 9999;
changes to the protected paths.

Builds on the card `operaton-dmn-dimensions`.
