package com.rg8.mobile;

/** Successful-export counter, kept separate from the cyclic visible letter. */
public final class SectionLabelSequence {
    private SectionLabelSequence() { }

    public static final class Token {
        public final long sequence;
        public final String label;

        private Token(long sequence) {
            if (sequence < 0) throw new IllegalArgumentException("Urutan section tidak valid.");
            this.sequence = sequence;
            label = String.valueOf((char) ('A' + sequence % 26));
        }

        public String endLabel() { return label + "′"; }
        public String arrowLabel() { return label + " → " + endLabel(); }
        public String csvId() { return label + "-" + label + "_prime"; }
    }

    public static Token token(long successfulExports) { return new Token(successfulExports); }

    /** A stale callback cannot consume a new letter, including after Z wraps to A. */
    public static long afterSuccessfulExport(long current, Token exported) {
        token(current);
        if (exported == null) throw new IllegalArgumentException("Identitas section diperlukan.");
        if (current != exported.sequence) return current;
        if (current == Long.MAX_VALUE) throw new IllegalStateException("Urutan ekspor telah mencapai batas.");
        return current + 1;
    }
}
