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
        assertEquals("[\"verdeling 2025 (geldig vanaf 2025 t/m 2025)\"]", smi.names().path("leftOut").toString());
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

    private static String table(String from, String to) throws Exception {
        String export = Files.readString(Path.of("test/tenttarief/smi.json"));
        assertTrue(export.contains(from), from);
        return new Smi(JSON.readTree(export.replace(from, to)), Map.of()).source();
    }

    private static String refusedTable(String from, String to) { return assertThrows(SmiRefusal.class, () -> table(from, to)).getMessage(); }

    @Test
    void aDecisionTableBecomesARulePerRowAndConclusion() throws Exception {
        assertEquals(Files.readString(Path.of("test/tenttarief/source.rgs")), table("", ""));
    }

    @Test
    void aConditionWithOnwaarIsNegatedAsAlefDoes() throws Exception {
        assertTrue(table("}}}} een {{t1:vergunning}} heeft", "}}}} geen {{t1:vergunning}} heeft").contains("• hij een vergunning heeft\n        • hij niet seizoengebonden is"));
        assertTrue(table("}}}} een {{t1:vergunning}} heeft", "}}}} leeg is").contains("• hij gevuld is\n        • hij niet seizoengebonden is"));
        assertTrue(refusedTable("}}}} een {{t1:vergunning}} heeft", "}}}} gelijk is aan {{t1:vergunning}}").contains("onwaar"));
    }

    @Test
    void anEmptyCellValueAsksWhetherThereIsAValue() throws Exception {
        assertTrue(table("{{t0:openingsdatum}} van {{o0:de {{t1:strandtent}}}}}} gelijk is aan", "{{t0:openingsdatum}} van {{o0:de {{t1:strandtent}}}}}} ongelijk is aan").contains("zijn openingsdatum gevuld is"));
        assertTrue(refusedTable("{{o0:dd. 1-6-2026}}", "{{o0:leeg}}").contains("'leeg'"));
        assertTrue(refusedTable("{{o1:{{t1:'kar'}}}}", "{{o1:leeg}}").contains("'leeg'"));
    }

    @Test
    void whatADecisionTableCannotSayIsRefused() {
        assertTrue(refusedTable("gelijk is aan", "groter of gelijk is aan").contains("a list under another comparison"));
        assertTrue(refusedTable("gelijk is aan", "ongelijk is aan").contains("a list under another comparison"));
        assertTrue(refusedTable("{{o0:onwaar}}", "{{o0:5}}").contains("another value than waar and onwaar"));
        assertTrue(refusedTable("\"concept\": \"BeslistabelVersie\"", "\"concept\": \"BeslistabelVersieHierarchisch\"").contains("BeslistabelVersieHierarchisch"));
        assertTrue(refusedTable("\"concept\": \"BtConditieCell\"", "\"concept\": \"BtCell\"").contains("BtCell"));
    }

    private static Smi plekhuur(String from, String to) throws Exception {
        String export = Files.readString(Path.of("test/plekhuur/smi.json"));
        assertTrue(export.contains(from), from);
        return new Smi(JSON.readTree(export.replace(from, to)), Map.of("standplek.vroeg", "geen"));
    }

    private static String refusedPlekhuur(String from, String to) { return assertThrows(SmiRefusal.class, () -> plekhuur(from, to).source()).getMessage(); }

    @Test
    void extensionsStandWithTheirObjectTypeAndParameterSetsBecomeCaseValues() throws Exception {
        Smi smi = plekhuur("", "");
        assertEquals(Files.readString(Path.of("test/plekhuur/source.rgs")), smi.source());
        assertEquals(JSON.readTree(Path.of("test/plekhuur/parameters.json").toFile()), smi.parameterSets());
    }

    @Test
    void anExtensionCannotRepeatAMemberOrExtendAnotherModel() {
        assertTrue(refusedPlekhuur("\"presentation\": \"startdatum\"", "\"presentation\": \"soort\"").contains("stands twice"));
        assertTrue(refusedPlekhuur("\"base\": {\n      \"$ref\": \"plek\"", "\"base\": {\n      \"$ref\": \"elsewhere\"").contains("another model"));
    }

    @Test
    void aParameterThatChangesOverTimeGetsItsValueForTheTimeOfTheSet() throws Exception {
        Smi smi = plekhuur("Numeriek(getal in €)", "Numeriek(getal in €) voor elk jaar");
        smi.source();
        JsonNode sets = smi.parameterSets();
        assertEquals(JSON.readTree("{\"timeline\": [{\"from\": \"2026-01-01\", \"to\": \"2026-07-01\", \"value\": {\"number\": \"2.5\"}}]}"), sets.get(0).path("parameters").path("PRIJS PER METER"));
        assertEquals(JSON.readTree("{\"timeline\": [{\"from\": \"2026-07-01\", \"value\": {\"number\": \"10/3\"}}]}"), sets.get(1).path("parameters").path("PRIJS PER METER"));
    }

    @Test
    void theTimeOfACharacteristicInAnExtensionMustBeToldToo() throws Exception {
        String export = Files.readString(Path.of("test/plekhuur/smi.json")).replace("Numeriek(getal in €)", "Numeriek(getal in €) voor elk jaar");
        assertTrue(refused(export, Map.of()).endsWith(": standplek.vroeg"));
    }

    @Test
    void aValueOfAnotherFormThanItsDatatypeIsRefused() {
        assertTrue(refusedPlekhuur("\"waarde\": \"2,5\"", "\"waarde\": \"1.234,5\"").contains("'1.234,5' of the parameter 'PRIJS PER METER'"));
        assertTrue(refusedPlekhuur("\"waarde\": \"waar\"", "\"waarde\": \"ja\"").contains("KORTING GELDT"));
        assertTrue(refusedPlekhuur("\"waarde\": \"duin\"", "\"waarde\": \"strand\"").contains("GRATIS SOORT"));
        assertTrue(refusedPlekhuur("\"waarde\": \"01-05-2026\"", "\"waarde\": \"2026\"").contains("SEIZOENSBEGIN"));
    }

    @Test
    void theDatesOfAValidityDecideNotItsText() throws Exception {
        assertTrue(plekhuur("", "").source().contains("Regel korting\n    geldig t/m dd. 30-6-2026\n"));
        assertTrue(refusedPlekhuur("\"tm\": \"2026-06-30\"", "\"until\": \"2026-06-30\"").contains("without a date"));
    }

    private static String strandmaat(String... changes) throws Exception {
        String export = Files.readString(Path.of("test/strandmaat/smi.json"));
        for (int i = 0; i < changes.length; i += 2) {
            assertTrue(export.contains(changes[i]), changes[i]);
            export = export.replace(changes[i], changes[i + 1]);
        }
        return new Smi(JSON.readTree(export), Map.of()).source();
    }

    private static String refusedStrandmaat(String... changes) { return assertThrows(SmiRefusal.class, () -> strandmaat(changes)).getMessage(); }

    @Test
    void aRuleOnARoleBecomesARuleOnItsOwnSubject() throws Exception {
        assertEquals(Files.readString(Path.of("test/strandmaat/source.rgs")), strandmaat());
    }

    @Test
    void aRuleOnARoleIsRefusedWhereItWouldMeanSomethingElse() throws Exception {
        JsonNode export = JSON.readTree(Path.of("test/strandmaat/smi.json").toFile());
        ((com.fasterxml.jackson.databind.node.ObjectNode) export.at("/rootnodes/0/elem/3/rollen/0")).put("single", false);
        assertTrue(assertThrows(SmiRefusal.class, () -> new Smi(export, Map.of()).source()).getMessage().contains("one maat can have several of them"));
        assertTrue(refusedStrandmaat("{{o1:een {{t0:invaller}}}} {{t1:is Vaste maat}}}}.", "{{o1:een {{t0:invaller}}}} {{t1:is Vaste maat}}}} indien {{t1:is Vaste maat}} daarbij.").contains("of another form"));
    }

    @Test
    void aConditionOverTwoRelationsKeepsItsNegation() throws Exception {
        String source = strandmaat("heeft geen {{t5:melding van opzegging}}", "heeft een {{t5:melding van opzegging}}");
        assertFalse(source.contains("heeft geen") || source.contains("geen melding"), source);
        assertTrue(refusedStrandmaat("heeft geen {{t5:melding van opzegging}}", "heeft nooit een {{t5:melding van opzegging}}").contains("over two relations of another form"));
    }
}
