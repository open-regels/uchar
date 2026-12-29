package dev.uchar.regelspraak.resolver;

import dev.uchar.regelspraak.emit.IrEmitter;
import dev.uchar.regelspraak.model.RegelSpraakModel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A fact creation over relations that are one-to-one at both ends (IR-SPEC WF-028). No side of such a relation holds the
 * link, but the wire names the relation and the role, which is all a reader needs. Before, the frontend refused the
 * rule with RGS-190 for want of a side.
 */
class OneToOneFactCreationTest {

    static final String LEASE = """
        Objecttype de Jutter (bezield)
            is geschorst kenmerk (bijvoeglijk);

        Objecttype de Hulp (bezield)
            is geschorst kenmerk (bijvoeglijk);

        Objecttype de Pacht
            het nummer Tekst;

        Feittype jutter heeft maat
            de jutter met maat Jutter
            de maat Hulp
        Eén jutter met maat heeft één maat

        Feittype jutter heeft pacht
            de pachtende jutter Jutter
            de pacht Pacht
        Eén pachtende jutter heeft één pacht

        Feittype hulp heeft pacht
            de meepachter Hulp
            de pacht Pacht
        Eén meepachter heeft één pacht

        """;

    static final String MATE = """
        Regel maat uit pacht
            geldig altijd
                Een maat van een pachtende jutter is een meepachter van de pacht van de pachtende jutter
                indien hij niet geschorst is.
        """;

    @Test void a_creation_over_one_to_one_relations_names_the_relations_and_the_roles() {
        RegelSpraakModel m = Resolver.resolve(LEASE + MATE);
        assertTrue(m.diagnostics.isEmpty(), () -> "onverwachte diagnostiek: " + m.diagnostics);
        String ir = IrEmitter.emit(m).replaceAll("\\s+", "");
        String creation = ir.substring(ir.indexOf("\"factCreations\""));
        for (String binding : new String[] {
                "\"factType\":\"jutterheeftmaat\"", "\"factType\":\"jutterheeftpacht\",\"role\":\"pacht\"",
                "\"factType\":\"hulpheeftpacht\",\"role\":\"meepachter\""})
            assertTrue(creation.contains(binding), () -> binding + " in:\n" + creation);
    }

    /** the same role from the same relation at both ends links nothing new, one-to-one or not */
    @Test void a_creation_of_the_relation_it_reads_stays_refused() {
        RegelSpraakModel m = Resolver.resolve(LEASE + """
            Regel maat uit maat
                geldig altijd
                    Een maat van een jutter met maat is een maat van de jutter met maat.
            """);
        assertTrue(m.diagnostics.stream().anyMatch(d -> d.code().equals("RGS-190")), () -> "" + m.diagnostics);
        assertTrue(m.factCreations.isEmpty());
    }
}
