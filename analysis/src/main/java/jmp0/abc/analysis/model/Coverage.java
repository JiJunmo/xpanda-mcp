package jmp0.abc.analysis.model;
public record Coverage(int scanned, int succeeded, int failed) {
    public static Coverage empty() { return new Coverage(0, 0, 0); }
    public String status() { return failed == 0 ? "complete" : succeeded == 0 ? "failed" : "partial"; }
}
