package com.ccs.sprig.core.rules;

import com.google.re2j.Matcher;
import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * One immutable, validated match/replace rule. Patterns use RE2 (linear time, no backtracking).
 * Body rules work on a byte-transparent ISO-8859-1 view, so non-text bytes pass through unchanged.
 */
public final class MatchReplaceRule {
    public enum Target { REQUEST_HEADER, REQUEST_BODY, RESPONSE_HEADER, RESPONSE_BODY }

    public static final int MAX_MATCH = 512, MAX_REPLACEMENT = 4096, MAX_COMMENT = 120;

    public final Target target;
    public final boolean enabled, regex;
    public final String match, replacement, host, comment;
    private final Pattern pattern;
    private final String wireReplacement;

    public MatchReplaceRule(Target target, boolean enabled, boolean regex, String match, String replacement, String host, String comment) {
        if (target == null) throw new IllegalArgumentException("Rule target is required");
        this.target = target; this.enabled = enabled; this.regex = regex;
        this.match = match == null ? "" : match;
        this.replacement = replacement == null ? "" : replacement;
        this.comment = comment == null ? "" : comment.trim();
        String scope = host == null ? "" : host.trim().toLowerCase(Locale.ROOT);
        if (scope.startsWith("*.")) scope = scope.substring(2);
        this.host = scope;
        if (this.match.length() > MAX_MATCH) throw new IllegalArgumentException("Match is limited to " + MAX_MATCH + " characters");
        if (this.replacement.length() > MAX_REPLACEMENT) throw new IllegalArgumentException("Replacement is limited to " + MAX_REPLACEMENT + " characters");
        if (this.comment.length() > MAX_COMMENT) throw new IllegalArgumentException("Comment is limited to " + MAX_COMMENT + " characters");
        if (!scope.isEmpty() && !scope.matches("[a-z0-9._:-]{1,253}")) throw new IllegalArgumentException("Rule host must be a host name or IP address");
        if (isHeader()) {
            if (hasLineBreak(this.match) || hasLineBreak(this.replacement)) throw new IllegalArgumentException("Header rules cannot contain line breaks");
            if (this.match.isEmpty() && !validHeaderLine(this.replacement)) throw new IllegalArgumentException("An empty header match adds a header: use \"Name: value\" as the replacement");
        } else if (this.match.isEmpty()) throw new IllegalArgumentException("Body rules need text or a pattern to match");
        if (this.match.isEmpty()) { pattern = null; wireReplacement = ""; return; }
        // Body text is matched through a UTF-8 → ISO-8859-1 byte view; header lines are already ISO-8859-1.
        String source = isHeader() ? this.match : wire(this.match);
        String replace = isHeader() ? this.replacement : wire(this.replacement);
        try { pattern = Pattern.compile(regex ? source : Pattern.quote(source), isHeader() ? Pattern.CASE_INSENSITIVE : 0); }
        catch (PatternSyntaxException invalid) { throw new IllegalArgumentException("Invalid RE2 pattern: " + invalid.getDescription()); }
        if (regex) { validateReplacement(replace, pattern); wireReplacement = replace; }
        else wireReplacement = Matcher.quoteReplacement(replace);
    }

    /** Rejects group references the pattern cannot satisfy before the rule can reach live traffic. */
    private static void validateReplacement(String replacement, Pattern pattern) {
        for (int i = 0; i < replacement.length(); i++) {
            char c = replacement.charAt(i);
            if (c == '\\') {
                if (++i >= replacement.length()) throw new IllegalArgumentException("Replacement ends with an unfinished \\ escape");
            } else if (c == '$') {
                if (i + 1 >= replacement.length()) throw new IllegalArgumentException("Write \\$ for a literal dollar sign in a regex replacement");
                char next = replacement.charAt(i + 1);
                if (next >= '0' && next <= '9') {
                    if (next - '0' > pattern.groupCount()) throw new IllegalArgumentException("Replacement refers to group $" + next + " but the pattern defines " + pattern.groupCount());
                } else if (next == '{') {
                    int close = replacement.indexOf('}', i + 2);
                    if (close < 0 || !pattern.namedGroups().containsKey(replacement.substring(i + 2, close)))
                        throw new IllegalArgumentException("Replacement refers to a named group the pattern does not define");
                    i = close;
                } else throw new IllegalArgumentException("Write \\$ for a literal dollar sign in a regex replacement");
            }
        }
    }

    public boolean isHeader() { return target == Target.REQUEST_HEADER || target == Target.RESPONSE_HEADER; }
    public boolean isRequest() { return target == Target.REQUEST_HEADER || target == Target.REQUEST_BODY; }
    /** True for the "empty match" form that appends {@link #replacement} as a new header. */
    public boolean addsHeader() { return isHeader() && match.isEmpty(); }

    public boolean appliesToHost(String candidate) {
        if (host.isEmpty()) return true;
        if (candidate == null) return false;
        String value = candidate.toLowerCase(Locale.ROOT);
        return value.equals(host) || value.endsWith("." + host);
    }

    /** Replaces every occurrence in one unit (a header line or a body view). Returns the same instance when unchanged. */
    String replaceIn(String unit) {
        if (pattern == null) return unit;
        Matcher matcher = pattern.matcher(unit);
        if (!matcher.find()) return unit;
        return matcher.replaceAll(wireReplacement);
    }

    /**
     * Preview for the editor: header rules treat each line of {@code sample} as one header,
     * body rules treat the whole sample as the body. Never touches live traffic.
     */
    public String preview(String sample) {
        String text = sample == null ? "" : sample;
        if (text.length() > 64 * 1024) throw new IllegalArgumentException("Preview sample is limited to 64 KiB");
        if (!isHeader()) return new String(replaceIn(wire(text)).getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
        StringBuilder result = new StringBuilder();
        for (String line : text.split("\\r?\\n", -1)) {
            if (line.isEmpty()) continue;
            String replaced = addsHeader() ? line : replaceIn(line);
            if (replaced.isEmpty()) continue;
            result.append(validHeaderLine(replaced) ? replaced : line).append('\n');
        }
        if (addsHeader()) result.append(replacement).append('\n');
        return result.toString();
    }

    static String wire(String text) { return new String(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1); }

    static boolean validHeaderLine(String line) {
        int colon = line.indexOf(':');
        if (colon <= 0 || !line.substring(0, colon).matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) return false;
        for (int i = colon + 1; i < line.length(); i++) {
            char c = line.charAt(i);
            if ((c < 32 && c != '\t') || c == 127 || c > 255) return false;
        }
        return true;
    }

    private static boolean hasLineBreak(String value) { return value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0; }
}
