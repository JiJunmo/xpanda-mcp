package jmp0.abc.analysis.fixtures;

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

public final class AnalysisFixtures {
    private AnalysisFixtures() { }

    public static byte[] abc() throws Exception {
        try (InputStream input = AnalysisFixtures.class.getResourceAsStream("/fixtures/md5.abc")) {
            if (input == null) throw new IllegalStateException("Missing bundled md5.abc fixture");
            return input.readAllBytes();
        }
    }

    public static Path abc(Path directory) throws Exception {
        return Files.write(directory.resolve("md5.abc"), abc());
    }

    public static Path archive(Path path, String manifest, boolean includeAbc) throws Exception {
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
    public static Path diagnosticAbc(Path directory) throws Exception {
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
        updateChecksum(bytes);
        return Files.write(directory.resolve("diagnostic.abc"), bytes);
    }

    /** A distinct project with the same code but a different class identity, for switch/isolation tests. */
    public static Path renamedAbc(Path directory) throws Exception {
        byte[] bytes = abc();
        byte[] original = "L_GLOBAL;".getBytes(StandardCharsets.UTF_8);
        byte[] replacement = "L_SECOND;".getBytes(StandardCharsets.UTF_8);
        int changed = 0;
        for (int offset = 0; offset <= bytes.length - original.length; offset++) {
            if (Arrays.equals(bytes, offset, offset + original.length, original, 0, original.length)) {
                System.arraycopy(replacement, 0, bytes, offset, replacement.length);
                changed++;
            }
        }
        if (changed != 1) throw new IllegalStateException("Expected exactly one class descriptor, found " + changed);
        updateChecksum(bytes);
        return Files.write(directory.resolve("renamed.abc"), bytes);
    }

    private static void updateChecksum(byte[] bytes) {
        Adler32 checksum = new Adler32();
        checksum.update(bytes, 12, bytes.length - 12);
        // Match the checksum mask used by the current core parser.
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(8, (int) (checksum.getValue() & 0x0fffffff));
    }

    /** Valid container and metadata, but one method has an invalid instruction. */
    public static Path failedMethodAbc(Path directory) throws Exception {
        byte[] bytes = abc();
        PandaFile file = new PandaFile(new ByteArrayInputStream(bytes));
        PandaMethodCode code = Arrays.stream(file.getIndexHeaders())
                .flatMap(index -> Arrays.stream(index.getPandaClasses()))
                .filter(clazz -> clazz.getName().getContent().equals("L_GLOBAL;"))
                .findFirst().orElseThrow().getPandaMethods().get("ff").getMethodCode();
        int start = code.getOffset().intValue();
        for (int field = 0; field < 4; field++) while ((bytes[start++] & 0x80) != 0) { }
        bytes[start] = (byte) 0xff;
        bytes[start + 1] = (byte) 0xff;
        updateChecksum(bytes);
        return Files.write(directory.resolve("failed-method.abc"), bytes);
    }

    public static Path multiArchive(Path directory) throws Exception {
        Path path = directory.resolve("multiple.hap");
        byte[] second = Files.readAllBytes(renamedAbc(directory));
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(path), StandardCharsets.UTF_8)) {
            zip.putNextEntry(new ZipEntry("ets/first.abc"));
            zip.write(abc());
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("ets/第二个.abc"));
            zip.write(second);
            zip.closeEntry();
        }
        return path;
    }
}
