package dev.uchar.operatondmn;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** What can be held without an engine; the meaning of the generated FEEL is held by test/replay.py. */
class OperatonDmnTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static String example() throws Exception { return Files.readString(Path.of("example/maandtoeslag/ir.json")); }

    private static OperatonDmn lower(String ir) throws Exception { return OperatonDmn.of(JSON.readTree(ir)); }

    @Test
    void decisionsCarryTheirRuleAndStatute() throws Exception {
        String dmn = lower(example()).dmn();
        assertTrue(dmn.contains("<uchar:rule name=\"maandtoeslag met partner\">"), dmn);
        assertTrue(dmn.contains("<uchar:statute>fictieve Toeslagregeling, art. 2 lid 2</uchar:statute>"));
        assertTrue(dmn.contains("<decision id=\"outcome\""));
    }

    @Test
    void theManifestNamesWhatEachDecisionDecides() throws Exception {
        JsonNode m = lower(example()).manifest();
        Set<String> names = new HashSet<>();
        m.forEach(d -> names.add(d.path("type").asText() + "." + d.path("attribute").asText()));
        assertEquals(Set.of("Aanvrager.eigen bijdrage", "Aanvrager.maandtoeslag", "Aanvrager.jaartoeslag"), names);
    }

    @Test
    void aNameIsMatchedWithoutRegardToCase() throws Exception {
        String ir = example();
        assertEquals(lower(ir).dmn(), lower(ir.replace("\"attribute\": \"toetsingsinkomen\"", "\"attribute\": \"ToetsingsInkomen\"")).dmn());
        assertTrue(ir.contains("\"attribute\": \"toetsingsinkomen\""));
    }

    @Test
    void aCreationIsPartOfTheOutcomeAndCarriesItsRule() throws Exception {
        OperatonDmn made = lower(Files.readString(Path.of("test/golden/objects-made-for-made-objects/ir.json")));
        Set<String> names = new HashSet<>();
        made.manifest().forEach(d -> names.add(d.path("creation").asText("")));
        assertEquals(Set.of("", "stel een betaalplan op", "stuur een herinnering"), names);
        assertTrue(made.dmn().contains("<uchar:rule name=\"stel een betaalplan op\">"));
    }

    @Test
    void aCreationOfFactsIsPartOfTheOutcomeAndNamesItsRelation() throws Exception {
        OperatonDmn made = lower(Files.readString(Path.of("test/golden/links-and-unique-keys/ir.json")));
        Set<String> facts = new HashSet<>();
        made.manifest().forEach(d -> { if (d.has("factCreation")) d.get("links").forEach(l -> facts.add(l.get("fact").asText())); });
        assertEquals(Set.of("zoneschip", "zonelading"), facts);
    }

    @Test
    void whatIsNotLoweredIsRefusedWithItsCode() throws Exception {
        String ir = example();
        assertEquals(DmnCode.INFER_FROM_EMPTY, refusal(ir.replaceFirst("\\{", "{\"inferFromEmpty\": false, ")));
        assertEquals(DmnCode.UNKNOWN_NAME, refusal(ir.replace("\"attribute\": \"toetsingsinkomen\"", "\"attribute\": \"inkomen\"")));
        assertEquals(DmnCode.DOCUMENT, refusal(ir.replace("uchar-ir-v1", "uchar-ir-v0")));
    }

    private static DmnCode refusal(String ir) { return assertThrows(Refusal.class, () -> lower(ir)).code(); }

    @Test
    void unitsFollowTheWorkedExamples() throws Exception { // RUNTIME-SEMANTICS ch. 2.6
        var cm = unit("cm", "m", 1, 100, 1);
        var m = unit("m", "m", 1, 1, 1);
        Units.Scaled area = Units.times(cm, m, 1); // 2 cm x 3 m = 600 cm^2
        assertEquals(Fraction.of(100, 1), area.factor());
        assertEquals(unit("cm", "m", 1, 100, 2), area.unit());
        assertEquals(Fraction.of(1, 10000), Units.convert(area.unit(), unit("m", "m", 1, 1, 2)));
        assertEquals(Fraction.ONE, Units.convert(Units.none(), m), "a value without a unit adopts the other's");
        assertEquals(DmnCode.INCOMPATIBLE_UNITS, assertThrows(Refusal.class, () -> Units.convert(m, unit("s", "s", 1, 1, 1))).code());
    }

    private static java.util.TreeMap<Units.Atom, Integer> unit(String name, String to, int num, int den, int exponent) throws Exception {
        return Units.of(JSON.readTree("{\"unit\": [{\"abbreviation\": \"" + name + "\", \"canonical\": \"" + to + "\", \"factorToCanonical\": {\"num\": " + num + ", \"den\": " + den
                + "}, \"exponent\": " + exponent + "}]}"));
    }

    @Test
    void refusalCodesAreUnique() {
        Set<String> ids = new HashSet<>();
        for (DmnCode c : DmnCode.values()) assertTrue(ids.add(c.id()), c.id());
    }

    @Test
    void aCycleThatNoChainOfObjectsOrdersIsRefused() throws Exception {
        int seen = 0;
        try (var dirs = Files.newDirectoryStream(Path.of("../../corpus/negative"), "wf045-instance-cycle-*")) {
            for (Path d : dirs) {
                String ir = Files.readString(d.resolve("ir.json"));
                assertEquals(DmnCode.CYCLE, refusal(ir), d.toString());
                seen++;
            }
        }
        assertTrue(seen > 0);
    }
}
