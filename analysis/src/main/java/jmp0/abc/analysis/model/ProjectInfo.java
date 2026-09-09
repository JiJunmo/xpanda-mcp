package jmp0.abc.analysis.model;

/** abcEntry is null for raw files; sha256 identifies the selected ABC bytes. */
public record ProjectInfo(String id, String path, String abcEntry, String sha256, int classCount) { }
