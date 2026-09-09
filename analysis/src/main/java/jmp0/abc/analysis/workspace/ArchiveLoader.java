package jmp0.abc.analysis.workspace;

import jmp0.abc.analysis.AnalysisException;
import jmp0.abc.analysis.model.ManifestInfo;
import jmp0.abc.analysis.model.ProjectInfo;
import jmp0.abc.file.PandaFile;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Reads into memory and closes every stream before publishing a project. No extraction directories. */
public final class ArchiveLoader {
    public AnalysisProject load(String path) {
        return load(path, null);
    }
    public AnalysisProject load(String path, String selectedEntry) {
        Path input = Path.of(path);
        if (!Files.exists(input)) throw new AnalysisException("FILE_NOT_FOUND", "File not found: " + path);
        try {
            PandaFile file;
            String abcEntry = null;
            ManifestInfo manifest;
            String name = input.getFileName().toString();
            if (!name.endsWith(".abc") && !name.endsWith(".hap") && !name.endsWith(".zip"))
                throw new AnalysisException("UNSUPPORTED_ARCHIVE", "Supported inputs are ABC, HAP and ZIP.");
            if (name.endsWith(".hap") || name.endsWith(".zip")) {
                try (ZipFile zip = new ZipFile(input.toFile())) {
                    var entries = zip.stream().filter(entry -> !entry.isDirectory() && entry.getName().endsWith(".abc"))
                            .map(ZipEntry::getName).sorted().toList();
                    if (entries.isEmpty()) throw new AnalysisException("PARSE_FAILED", "No .abc file found in archive: " + path);
                    if (selectedEntry == null && entries.size() > 1)
                        throw new AnalysisException("ARCHIVE_ENTRY_REQUIRED", "Select one ABC with abcEntry.").withCandidates(entries);
                    String selected = selectedEntry == null ? entries.get(0) : selectedEntry;
                    if (!entries.contains(selected)) throw new AnalysisException("ARCHIVE_ENTRY_REQUIRED", "abcEntry was not found.").withCandidates(entries);
                    if (java.util.Collections.frequency(entries, selected) != 1)
                        throw new AnalysisException("AMBIGUOUS_ARCHIVE_ENTRY", "Duplicate ZIP entry name: " + selected);
                    ZipEntry abc = zip.getEntry(selected);
                    abcEntry = abc.getName();
                    try (InputStream stream = zip.getInputStream(abc)) { file = new PandaFile(stream); }
                    ZipEntry module = zip.stream().filter(entry -> !entry.isDirectory()
                                    && (entry.getName().equals("module.json") || entry.getName().endsWith("/module.json")))
                            .findFirst().orElse(null);
                    if (module == null) {
                        manifest = new ManifestInfo(ManifestInfo.Status.MISSING, null, null);
                    } else {
                        try (InputStream stream = zip.getInputStream(module)) {
                            manifest = new ManifestInfo(ManifestInfo.Status.PRESENT, module.getName(),
                                    new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                        }
                    }
                }
            } else {
                if (selectedEntry != null) throw new AnalysisException("INVALID_ARGUMENT", "abcEntry is only valid for HAP/ZIP inputs.");
                try (InputStream stream = Files.newInputStream(input)) { file = new PandaFile(stream); }
                manifest = new ManifestInfo(ManifestInfo.Status.RAW_ABC, null, null);
            }
            int classes = (int) Arrays.stream(file.getIndexHeaders()).flatMap(index -> Arrays.stream(index.getPandaClasses()))
                    .map(clazz -> clazz.getOffset().longValue()).distinct().count();
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file.getData()));
            ProjectInfo info = new ProjectInfo(UUID.randomUUID().toString(), path, abcEntry, digest, classes);
            return new AnalysisProject(info, file, manifest);
        } catch (AnalysisException e) {
            throw e;
        } catch (Exception e) {
            throw new AnalysisException("PARSE_FAILED", "Failed to parse PandaFile from " + path + ": " + e.getMessage(), e);
        }
    }
}
