package jmp0.abc.analysis.model;

public record ManifestInfo(Status status, String entry, String content) {
    public enum Status { PRESENT, RAW_ABC, MISSING }
}
