package dev.uchar.operatondmn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * {@code java -jar … ir.json} writes the DMN to standard output; {@code --batch ir.json …} writes one JSON line per
 * document, {"dmn", "manifest"} or {"refusal"}.
 */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws IOException {
        System.setOut(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), false, StandardCharsets.UTF_8));
        ObjectMapper json = new ObjectMapper();
        if (args.length > 1 && args[0].equals("--batch")) {
            for (String file : Arrays.asList(args).subList(1, args.length)) {
                ObjectNode line = json.createObjectNode();
                try {
                    OperatonDmn d = OperatonDmn.of(json.readTree(Files.readString(Path.of(file))));
                    line.put("dmn", d.dmn()).set("manifest", d.manifest());
                } catch (Refusal r) {
                    line.put("refusal", r.getMessage());
                }
                System.out.println(json.writeValueAsString(line));
            }
        } else if (args.length == 1) {
            try {
                System.out.print(OperatonDmn.of(json.readTree(Files.readString(Path.of(args[0])))).dmn());
            } catch (Refusal r) {
                System.err.println("REFUSED " + r.getMessage());
                System.exit(2);
            }
        } else {
            System.err.println("usage: [--batch] ir.json …");
            System.exit(64);
        }
        System.out.flush();
    }
}
