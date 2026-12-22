package com.ccs.sprig.core.sequencer;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Statistical randomness estimate for a sample of tokens (session identifiers, CSRF tokens, reset codes).
 * Character-level analysis tests each position's character distribution and position-wise transitions;
 * bit-level analysis converts each token into a mixed-radix integer and tests every bit position for
 * frequency, block frequency and runs against the exact distribution that a uniform token would have.
 * Results are estimates at 1% significance: a large sample is needed for meaningful power, and passing
 * says nothing about predictability from the generator's design or seed.
 */
public final class SequencerAnalysis {
    public static final int MIN_TOKENS = 100, MAX_TOKENS = 20_000, MAX_TOKEN_LENGTH = 512, MAX_BITS = 1024;
    public static final long MAX_TOTAL_CHARS = 4L * 1024 * 1024;
    public static final double SIGNIFICANCE = 0.01;
    public enum Rating { GOOD, REASONABLE, POOR, VERY_POOR }

    public static final class Position {
        public final int index, distinct;
        public final double distributionP, transitionP, bits;
        public final boolean pass;
        Position(int index, int distinct, double distributionP, double transitionP) {
            this.index = index; this.distinct = distinct; this.distributionP = distributionP; this.transitionP = transitionP;
            pass = distinct > 1 && distributionP >= SIGNIFICANCE && transitionP >= SIGNIFICANCE;
            bits = distinct > 1 ? Math.log(distinct) / Math.log(2) : 0;
        }
    }

    public static final class Bit {
        public final int index;
        public final double expectedOnes, observedOnes, frequencyP, blockP, runsP;
        public final boolean pass;
        Bit(int index, double expected, double observed, double frequencyP, double blockP, double runsP) {
            this.index = index; this.expectedOnes = expected; this.observedOnes = observed;
            this.frequencyP = frequencyP; this.blockP = blockP; this.runsP = runsP;
            pass = frequencyP >= SIGNIFICANCE && blockP >= SIGNIFICANCE && runsP >= SIGNIFICANCE;
        }
    }

    /** FIPS 140-2 (2001) power-up tests on the first 20,000 bits; only when every position uses a power-of-two alphabet. */
    public static final class Fips {
        public final int monobit, longestRun;
        public final double poker;
        public final boolean monobitPass, pokerPass, runsPass, longRunPass;
        Fips(int monobit, double poker, boolean runsPass, int longestRun) {
            this.monobit = monobit; this.poker = poker; this.longestRun = longestRun; this.runsPass = runsPass;
            monobitPass = monobit > 9725 && monobit < 10275;
            pokerPass = poker > 2.16 && poker < 46.17;
            longRunPass = longestRun < 26;
        }
        public boolean pass() { return monobitPass && pokerPass && runsPass && longRunPass; }
    }

    public final int count, distinctTokens, minLength, maxLength, analyzedLength, totalBits;
    public final String charset;
    public final List<Position> positions;
    public final List<Bit> bits;
    public final double characterEntropy;
    public final int effectiveBits;
    public final boolean bitsTruncated, powerOfTwoAlphabet;
    public final Fips fips;
    public final Rating rating;

    private SequencerAnalysis(List<String> tokens) {
        count = tokens.size();
        distinctTokens = new HashSet<>(tokens).size();
        int min = Integer.MAX_VALUE, max = 0;
        TreeSet<Character> all = new TreeSet<>();
        for (String t : tokens) { min = Math.min(min, t.length()); max = Math.max(max, t.length()); for (int i = 0; i < t.length(); i++) all.add(t.charAt(i)); }
        minLength = min; maxLength = max; analyzedLength = min;
        StringBuilder cs = new StringBuilder();
        for (char c : all) { if (cs.length() >= 256) break; cs.append(c); }
        charset = cs.toString();

        // Per-position alphabets over the common prefix length.
        List<char[]> alphabets = new ArrayList<>();
        List<Position> pos = new ArrayList<>();
        double entropy = 0;
        boolean pow2 = true;
        for (int p = 0; p < analyzedLength; p++) {
            TreeSet<Character> set = new TreeSet<>();
            for (String t : tokens) set.add(t.charAt(p));
            char[] alphabet = new char[set.size()];
            int i = 0; for (char c : set) alphabet[i++] = c;
            alphabets.add(alphabet);
            int k = alphabet.length;
            if (Integer.bitCount(k) != 1) pow2 = false;
            Position position = position(tokens, p, alphabet);
            pos.add(position);
            if (position.pass) entropy += position.bits;
        }
        positions = Collections.unmodifiableList(pos);
        characterEntropy = entropy;
        powerOfTwoAlphabet = pow2 && analyzedLength > 0;

        // Bit level: v = mixed-radix value of the token over per-position alphabets.
        BigInteger range = BigInteger.ONE;
        for (char[] a : alphabets) range = range.multiply(BigInteger.valueOf(a.length));
        int width = range.subtract(BigInteger.ONE).bitLength();
        bitsTruncated = width > MAX_BITS;
        totalBits = Math.min(width, MAX_BITS);
        BitSet[] columns = new BitSet[totalBits];
        for (int j = 0; j < totalBits; j++) columns[j] = new BitSet(count);
        BitSet stream = new BitSet();
        int streamBits = 0;
        for (int n = 0; n < count; n++) {
            String t = tokens.get(n);
            BigInteger v = BigInteger.ZERO;
            for (int p = 0; p < analyzedLength; p++) {
                char[] a = alphabets.get(p);
                v = v.multiply(BigInteger.valueOf(a.length)).add(BigInteger.valueOf(java.util.Arrays.binarySearch(a, t.charAt(p))));
            }
            for (int j = 0; j < totalBits; j++) if (v.testBit(j)) columns[j].set(n);
            if (powerOfTwoAlphabet) for (int j = 0; j < width && streamBits < 20_000; j++) { if (v.testBit(j)) stream.set(streamBits); streamBits++; }
        }
        List<Bit> bitResults = new ArrayList<>();
        int passing = 0;
        for (int j = 0; j < totalBits; j++) {
            double expected = onesProbability(range, j);
            Bit bit = bit(j, columns[j], count, expected);
            bitResults.add(bit);
            if (bit.pass) passing++;
        }
        bits = Collections.unmodifiableList(bitResults);
        effectiveBits = passing;
        fips = powerOfTwoAlphabet && streamBits >= 20_000 ? fips(stream) : null;
        rating = passing >= 64 ? Rating.GOOD : passing >= 32 ? Rating.REASONABLE : passing >= 16 ? Rating.POOR : Rating.VERY_POOR;
    }

    /** All-or-nothing validation; tokens are kept in collection order because order matters for the tests. */
    public static SequencerAnalysis analyze(List<String> tokens) {
        if (tokens == null || tokens.size() < MIN_TOKENS) throw new IllegalArgumentException("Collect at least " + MIN_TOKENS + " tokens");
        if (tokens.size() > MAX_TOKENS) throw new IllegalArgumentException("Use at most " + MAX_TOKENS + " tokens");
        long chars = 0;
        for (String t : tokens) {
            if (t == null || t.isEmpty()) throw new IllegalArgumentException("Tokens must not be empty");
            if (t.length() > MAX_TOKEN_LENGTH) throw new IllegalArgumentException("Tokens are limited to " + MAX_TOKEN_LENGTH + " characters");
            chars += t.length();
        }
        if (chars > MAX_TOTAL_CHARS) throw new IllegalArgumentException("Token sample exceeds 4 MiB");
        return new SequencerAnalysis(new ArrayList<>(tokens));
    }

    /** Splits pasted text into tokens (one per line), trimming whitespace and skipping blank lines. */
    public static List<String> lines(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        if (text.length() > MAX_TOTAL_CHARS) throw new IllegalArgumentException("Pasted sample exceeds 4 MiB");
        for (String line : text.split("\r?\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            if (out.size() >= MAX_TOKENS) throw new IllegalArgumentException("Use at most " + MAX_TOKENS + " tokens");
            out.add(t);
        }
        return out;
    }

    public int duplicates() { return count - distinctTokens; }

    private static Position position(List<String> tokens, int p, char[] alphabet) {
        int k = alphabet.length, n = tokens.size();
        if (k < 2) return new Position(p, k, 0, 0);
        long[] counts = new long[k], transitions = new long[k];
        int previous = -1;
        for (String t : tokens) {
            int index = java.util.Arrays.binarySearch(alphabet, t.charAt(p));
            counts[index]++;
            if (previous >= 0) transitions[Math.floorMod(index - previous, k)]++;
            previous = index;
        }
        return new Position(p, k, chiUniform(counts, n), chiUniform(transitions, n - 1));
    }

    private static double chiUniform(long[] counts, long total) {
        if (total <= 0) return 0;
        double expected = (double) total / counts.length, chi = 0;
        for (long c : counts) chi += (c - expected) * (c - expected) / expected;
        return Statistics.chiSquareP(chi, counts.length - 1);
    }

    /** Exact probability that bit j is set for v uniform on [0, range). */
    static double onesProbability(BigInteger range, int j) {
        BigInteger period = BigInteger.ONE.shiftLeft(j + 1), half = BigInteger.ONE.shiftLeft(j);
        BigInteger[] qr = range.divideAndRemainder(period);
        BigInteger ones = qr[0].multiply(half).add(qr[1].subtract(half).max(BigInteger.ZERO));
        return new java.math.BigDecimal(ones).divide(new java.math.BigDecimal(range), java.math.MathContext.DECIMAL64).doubleValue();
    }

    private static Bit bit(int j, BitSet column, int n, double p) {
        int ones = column.cardinality();
        double observed = (double) ones / n;
        if (p <= 0 || p >= 1) return new Bit(j, p, observed, 0, 0, 0);
        double frequency = Statistics.erfc(Math.abs(ones - n * p) / Math.sqrt(2.0 * n * p * (1 - p)));
        int m = Math.max(20, n / 100), blocks = n / m;
        double chi = 0;
        for (int b = 0; b < blocks; b++) {
            int s = column.get(b * m, (b + 1) * m).cardinality();
            chi += (s - m * p) * (s - m * p) / (m * p * (1 - p));
        }
        double block = blocks > 0 ? Statistics.chiSquareP(chi, blocks) : 0;
        double runs;
        double pi = observed;
        if (pi <= 0 || pi >= 1) runs = 0;
        else {
            int v = 1;
            for (int i = 1; i < n; i++) if (column.get(i) != column.get(i - 1)) v++;
            runs = Statistics.erfc(Math.abs(v - 2.0 * n * pi * (1 - pi)) / (2.0 * Math.sqrt(2.0 * n) * pi * (1 - pi)));
        }
        return new Bit(j, p, observed, frequency, block, runs);
    }

    private static Fips fips(BitSet bits) {
        int ones = bits.get(0, 20_000).cardinality();
        int[] f = new int[16];
        for (int i = 0; i < 5000; i++) {
            int value = 0;
            for (int b = 0; b < 4; b++) value = (value << 1) | (bits.get(i * 4 + b) ? 1 : 0);
            f[value]++;
        }
        double sum = 0;
        for (int c : f) sum += (double) c * c;
        double poker = 16.0 / 5000.0 * sum - 5000.0;
        int[][] limits = {{2315, 2685}, {1114, 1386}, {527, 723}, {240, 384}, {103, 209}, {103, 209}};
        int[][] runs = new int[2][6];
        int longest = 0, length = 1;
        for (int i = 1; i <= 20_000; i++) {
            if (i < 20_000 && bits.get(i) == bits.get(i - 1)) { length++; continue; }
            int kind = bits.get(i - 1) ? 1 : 0;
            runs[kind][Math.min(length, 6) - 1]++;
            longest = Math.max(longest, length);
            length = 1;
        }
        boolean runsPass = true;
        for (int kind = 0; kind < 2; kind++) for (int r = 0; r < 6; r++) runsPass &= runs[kind][r] >= limits[r][0] && runs[kind][r] <= limits[r][1];
        return new Fips(ones, poker, runsPass, longest);
    }

    /** Character set summary used by the UI, for example "0-9a-f (16)". */
    public String charsetSummary() {
        Set<Character> set = new TreeSet<>();
        for (char c : charset.toCharArray()) set.add(c);
        return charset.length() <= 64 ? charset + " (" + set.size() + ")" : charset.substring(0, 64) + "… (" + set.size() + ")";
    }
}
