package dev.uchar.alefsmi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code smi.json out-dir [--kenmerk type.name=dag]…}: writes source.rgs and names.json.
 * {@code --names names.json ir.json}: puts the names of ALEF back in the IR that the RegelSpraak frontend made.
 * A refusal prints its reason, writes nothing and exits with 2.
 */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws IOException {
        ObjectMapper json = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        if (args.length == 3 && args[0].equals("--names")) {
            Map<String, String> joined = new LinkedHashMap<>();
            json.readTree(Path.of(args[1]).toFile()).path("names").properties().forEach(e -> joined.put(e.getKey(), e.getValue().asText()));
            JsonNode ir = json.readTree(Path.of(args[2]).toFile());
            Names.restore(ir, joined);
            Files.writeString(Path.of(args[2]), json.writeValueAsString(ir) + "\n");
            return;
        }
        Map<String, String> periods = new LinkedHashMap<>();
        boolean usage = args.length < 2 || args.length % 2 != 0 || args[0].startsWith("--");
        for (int i = 2; !usage && i < args.length; i += 2) {
            int eq = args[i + 1].lastIndexOf('=');
            usage = !args[i].equals("--kenmerk") || eq < 0;
            if (!usage) periods.put(args[i + 1].substring(0, eq), args[i + 1].substring(eq + 1));
        }
        if (usage) {
            System.err.println("usage: <smi.json> <out-dir> [--kenmerk <type>.<name>=<dag|week|maand|kwartaal|jaar|geen>]… | --names <names.json> <ir.json>");
            System.exit(1);
        }
        try {
            Smi smi = new Smi(json.readTree(Path.of(args[0]).toFile()), periods);
            String source = smi.source();
            Path out = Files.createDirectories(Path.of(args[1]));
            Files.writeString(out.resolve("source.rgs"), source);
            Files.writeString(out.resolve("names.json"), json.writeValueAsString(smi.names()) + "\n");
        } catch (SmiRefusal r) {
            System.err.println("REFUSED " + r.getMessage());
            System.exit(2);
        }
    }
}
