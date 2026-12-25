package com.ahuva.ipfinder.core;

/** Finding severity, ordered high-to-low, with a rollup score and a display colour. */
public enum Severity {
    CRITICAL(4, 10, 0xFFD5004A, "Critical"),
    HIGH(3, 7, 0xFFE5484D, "High"),
    MEDIUM(2, 4, 0xFFF2A93B, "Medium"),
    LOW(1, 2, 0xFF3B82F6, "Low"),
    INFO(0, 0, 0xFF8A9099, "Info");

    public final int rank;
    public final int score;
    public final int color;
    public final String label;

    Severity(int rank, int score, int color, String label) {
        this.rank = rank;
        this.score = score;
        this.color = color;
        this.label = label;
    }

    /** Short one-letter badge for dense lists. */
    public String badge() {
        return label.substring(0, 1);
    }

    public static Severity max(Severity a, Severity b) {
        return a.rank >= b.rank ? a : b;
    }
}
