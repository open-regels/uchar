package dev.uchar.alefsmi;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SmiTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, String> TOLD = Map.of("afdracht.rentedragend", "dag");

    private static String export() throws Exception { return Files.readString(Path.of("test/afdracht/smi.json")); }

    private static String refused(String export, Map<String, String> periods) {
        return assertThrows(SmiRefusal.class, () -> new Smi(JSON.readTree(export), periods).source()).getMessage();
    }

    private static String refused(String from, String to) throws Exception {
        assertTrue(export().contains(from), from);
        return refused(export().replace(from, to), TOLD);
    }

    @Test
    void theExportBecomesTheSource() throws Exception {
        assertEquals(Files.readString(Path.of("test/afdracht/source.rgs")), new Smi(JSON.readTree(export()), TOLD).source());
    }

    @Test
    void namesLeadBackToAlef() throws Exception {
        Smi smi = new Smi(JSON.readTree(export()), TOLD);
        smi.source();
        JsonNode n = smi.names();
        assertEquals("aantal dagen dat rente loopt", n.path("names").path("aantal-dagen-dat-rente-loopt").asText());
        assertEquals(5, n.path("rules").size());
        JsonNode ir = JSON.readTree("{\"a\": [{\"name\": \"aantal-dagen-dat-rente-loopt\", \"snippet\": \"het aantal-dagen-dat-rente-loopt\"}]}");
        Names.restore(ir, Map.of("aantal-dagen-dat-rente-loopt", "aantal dagen dat rente loopt"));
        assertEquals("{\"a\":[{\"name\":\"aantal dagen dat rente loopt\",\"snippet\":\"het aantal-dagen-dat-rente-loopt\"}]}", ir.toString());
    }

    @Test
    void theTimeOfACharacteristicMustBeTold() throws Exception {
        assertTrue(refused(export(), Map.of()).contains("afdracht.rentedragend"));
        assertTrue(refused(export(), Map.of("afdracht.rentedragend", "dag", "afdracht.x", "dag")).contains("afdracht.x"));
        assertTrue(refused(export(), Map.of("afdracht.rentedragend", "day")).contains("day"));
    }

    @Test
    void whatIsNotKnownIsRefusedByName() throws Exception {
        assertTrue(refused("\"concept\": \"Domein\"", "\"concept\": \"FeitType\"").contains("FeitType"));
        assertTrue(refused("\"concept\": \"RegelVersie\"", "\"concept\": \"Beslistabel\"").contains("Beslistabel"));
        assertTrue(refused("\"eenheid\": \"€/mnd\"", "\"eenheid\": \"$/mnd\"").contains("'$'"));
        assertTrue(refused("\"smiVersion\": \"1.0\"", "\"smiVersion\": \"2.0\"").contains("2.0"));
        assertTrue(refused("naar beneden afgerond op een geheel getal}}}}", "naar beneden afgerond op een geheel getal}}").contains("not closed"));
    }

    @Test
    void aRateIsReadAsAPercentageOfAValueOnly() throws Exception {
        assertTrue(refused("{{t2:de VERZUIMRENTEVOET}}}} van ", "{{t2:de VERZUIMRENTEVOET}}}} plus ").contains("percentage per unit of time"));
    }

    @Test
    void aListInsideAListGetsADeeperSign() throws Exception {
        String simple = "- {{o7:{{o8:de dag}} is geen {{t6:schrikkeldag}}}}", nested = "- {{o4:er aan alle volgende voorwaarden wordt voldaan: - {{o7:{{o8:de dag}} is geen {{t6:schrikkeldag}}}}}}";
        assertTrue(export().contains(simple));
        String source = new Smi(JSON.readTree(export().replace(simple, nested)), TOLD).source();
        assertTrue(source.contains("\n        • er aan alle volgende voorwaarden wordt voldaan:\n            •• de dag is geen schrikkeldag"), source);
    }

    @Test
    void aNameWithAKeywordOrAPhraseIsJoined() {
        assertEquals("gewicht-afgerond-half-richting-nul", new Names().member("gewicht afgerond half richting nul"));
        assertEquals("aantal-karren", new Names().member("aantal karren"));
        assertEquals("te betalen bedrag", new Names().member("te betalen bedrag"));
    }

    private static String kustpost(String from, String to, Integer year) throws Exception {
        String export = Files.readString(Path.of("test/kustpost/smi.json"));
        assertTrue(export.contains(from), from);
        return new Smi(JSON.readTree(export.replace(from, to)), Map.of(), Map.of(), Set.of("strand.kustpost"), year).source();
    }

    private static String refusedKustpost(String from, String to, Integer year) { return assertThrows(SmiRefusal.class, () -> kustpost(from, to, year)).getMessage(); }

    @Test
    void anAllocationOfTheCalculationYearBecomesTheSource() throws Exception {
        assertEquals(Files.readString(Path.of("test/kustpost/source.rgs")), kustpost("", "", 2026));
        String equal = kustpost("", "", 2025);
        assertTrue(equal.contains("waarbij wordt verdeeld in gelijke delen."), equal);
        assertFalse(equal.contains("verdeling 2026"));
        Smi smi = new Smi(JSON.readTree(Path.of("test/kustpost/smi.json").toFile()), Map.of(), Map.of(), Set.of("strand.kustpost"), 2026);
        smi.source();
        assertEquals("[\"verdeling 2025 (geldig van 2025 t/m 2025)\"]", smi.names().path("leftOut").toString());
    }

    @Test
    void whatAnAllocationInUcharCannotSayIsRefused() throws Exception {
        assertTrue(refusedKustpost("toenemend {{t4:aanmeldjaar}}", "toenemend {{t4:aanmeldjaar}} en daarbinnen op volgorde van afnemend {{t5:aantal karren}}", 2026).contains("more than one attribute"));
        assertTrue(refusedKustpost("verdeeld in gelijke delen}}", "verdeeld in gelijke delen: - met een maximum van de {{t0:vangstruimte}}}}", 2025).contains("maximum"));
        assertTrue(refusedKustpost("afgerond op 0", "met half richting nul afgerond op 0", 2026).contains("half towards zero"));
    }

    @Test
    void aModelIsChosenByName() throws Exception {
        JsonNode export = JSON.readTree(Path.of("test/kustpost/smi.json").toFile());
        assertTrue(assertThrows(SmiRefusal.class, () -> new Smi(export, Map.of(), Map.of(), Set.of("strand"), null)).getMessage().contains("strand"));
        assertTrue(assertThrows(SmiRefusal.class, () -> new Smi(export, Map.of()).source()).getMessage().contains("Dimensie"));
    }

    private static final Map<String, String> DIMENSIONS = Map.of("getijpost.vondsten", "telling,seizoen", "getijpost.bezoekers", "seizoen");

    private static String getijpost(String from, String to, Map<String, String> dimensions) throws Exception {
        String export = Files.readString(Path.of("test/getijpost/smi.json"));
        assertTrue(export.contains(from), from);
        return new Smi(JSON.readTree(export.replace(from, to)), Map.of(), dimensions, Set.of(), null).source();
    }

    private static String refusedGetijpost(String from, String to, Map<String, String> dimensions) { return assertThrows(SmiRefusal.class, () -> getijpost(from, to, dimensions)).getMessage(); }

    @Test
    void enumerationsDimensionsAndTimesOfDayBecomeTheSource() throws Exception {
        assertEquals(Files.readString(Path.of("test/getijpost/source.rgs")), getijpost("", "", DIMENSIONS));
    }

    @Test
    void theDimensionsOfAnAttributeMustBeTold() {
        assertTrue(refusedGetijpost("", "", Map.of()).contains("--dimensie getijpost.vondsten="));
        assertTrue(refusedGetijpost("", "", Map.of("getijpost.vondsten", "telling", "getijpost.bezoekers", "seizoen")).contains("has 2 of the dimensions"));
        assertTrue(refusedGetijpost("", "", Map.of("getijpost.vondsten", "telling,getij", "getijpost.bezoekers", "seizoen")).contains("getij"));
        assertTrue(refusedGetijpost("", "", Map.of("getijpost.vondsten", "telling,seizoen", "getijpost.bezoekers", "seizoen", "getijpost.soort", "seizoen")).contains("getijpost.soort"));
    }

    @Test
    void aTimeThatUcharCannotSayIsRefused() throws Exception {
        assertTrue(refusedGetijpost("8:30:00.0", "8:30:00.0001", DIMENSIONS).contains("millisecond"));
        assertTrue(getijpost("8:30:00.0", "18:30:00.120000000", DIMENSIONS).contains("dd. 1-7-2026 18:30:00.120"));
        assertTrue(refusedGetijpost("\"granulariteit\": \"nanoseconde\"", "\"granulariteit\": \"uur\"", DIMENSIONS).contains("DatumTijdType"));
        assertTrue(refusedGetijpost(", maand: ", ", ", DIMENSIONS).contains("point in time"));
    }

    @Test
    void aCountOverADimensionIsRefused() {
        assertTrue(refusedGetijpost("het maximum van ", "het aantal voorkomens van ", DIMENSIONS).contains("count over a dimension"));
    }
}
