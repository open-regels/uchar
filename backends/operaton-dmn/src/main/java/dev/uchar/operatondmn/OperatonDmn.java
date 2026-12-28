package dev.uchar.operatondmn;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * The entry of the backend: a {@code uchar-ir-v1} document as DMN 1.3 for Operaton 2.1.5.
 *
 * @param dmn the model; its decision {@code outcome} gives every derived member with the rule that decided it
 * @param manifest per decision id of the outcome what it decides, and the names of its rules
 */
public record OperatonDmn(String dmn, JsonNode manifest) {
    /** @throws Refusal for a form this backend does not lower */
    public static OperatonDmn of(JsonNode document) { return new Lowering(Cells.expand(Model.inlined(document))).lower(); }
}
