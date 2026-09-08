package jmp0.abc.mcp;

import jmp0.abc.file.PandaFile;
import jmp0.abc.file.method.PandaMethodCode;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.Adler32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class McpFixtures {
    static byte[] abc() throws Exception {
        try (InputStream input = McpFixtures.class.getResourceAsStream("/fixtures/md5.abc")) {
            if (input == null) throw new IllegalStateException("Missing bundled md5.abc fixture");
            return input.readAllBytes();
        }
    }

    static Path abc(Path directory) throws Exception {
        return Files.write(directory.resolve("md5.abc"), abc());
    }

    static Path archive(Path path, String manifest, boolean includeAbc) throws Exception {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(path), StandardCharsets.UTF_8)) {
            if (includeAbc) {
                zip.putNextEntry(new ZipEntry("ets/modules.abc"));
                zip.write(abc());
                zip.closeEntry();
            }
            if (manifest != null) {
                zip.putNextEntry(new ZipEntry("module.json"));
                zip.write(manifest.getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return path;
    }

    /** Keep the sample's metadata, replacing ff with known-but-unhandled ldsymbol instructions. */
    static Path diagnosticAbc(Path directory) throws Exception {
        byte[] bytes = abc();
        PandaFile file = new PandaFile(new ByteArrayInputStream(bytes));
        PandaMethodCode code = Arrays.stream(file.getIndexHeaders())
                .flatMap(index -> Arrays.stream(index.getPandaClasses()))
                .filter(clazz -> clazz.getName().getContent().equals("L_GLOBAL;"))
                .findFirst().orElseThrow().getPandaMethods().get("ff").getMethodCode();
        int start = code.getOffset().intValue();
        // Four ULEB128 fields precede instructions: registers, arguments, code size, try count.
        for (int field = 0; field < 4; field++) {
            while ((bytes[start++] & 0x80) != 0) { }
        }
        int end = start + code.getCodeSize().intValue();
        Arrays.fill(bytes, start, end, (byte) 0xad); // ldsymbol: known opcode, generic decoder fallback
        bytes[end - 1] = 0x65; // returnundefined: terminates the basic block
        Adler32 checksum = new Adler32();
        checksum.update(bytes, 12, bytes.length - 12);
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(8, (int) checksum.getValue());
        return Files.write(directory.resolve("diagnostic.abc"), bytes);
    }
}
