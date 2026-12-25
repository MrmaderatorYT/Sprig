package com.ccs.sprig.core.session;

import com.ccs.sprig.core.codec.RequestText;
import com.ccs.sprig.core.model.Exchange;
import com.google.re2j.Matcher;
import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A recorded login sequence: up to ten requests replayed in order. Each step may use earlier variables
 * as {@code ${sprig:name}} in its request text and may extract new variables from its response with an
 * RE2 expression (first capturing group), a response header or a Set-Cookie value.
 */
public final class Macro {
    public static final int MAX_STEPS = 10, MAX_EXTRACTIONS = 10, MAX_VALUE = 4096;
    static final String VARIABLE_NAME = "[A-Za-z][A-Za-z0-9_-]{0,39}";
    private static final java.util.regex.Pattern PLACEHOLDER = java.util.regex.Pattern.compile("\\$\\{sprig:(" + VARIABLE_NAME + ")\\}");
    public enum Source { BODY_REGEX, HEADER, COOKIE }
    @FunctionalInterface public interface Transport { Exchange send(String url, byte[] raw, String protocol) throws IOException; }

    public static final class Extraction {
        public final String variable, expression;
        public final Source source;
        final Pattern pattern;
        public Extraction(String variable, Source source, String expression) {
            if (variable == null || !variable.matches(VARIABLE_NAME)) throw new IllegalArgumentException("Variable names start with a letter and use letters, digits, _ or -");
            if (source == null || expression == null || expression.isEmpty() || expression.length() > 1000) throw new IllegalArgumentException("Extraction needs a source and an expression");
            Pattern compiled = null;
            if (source == Source.BODY_REGEX) {
                try { compiled = Pattern.compile(expression); } catch (PatternSyntaxException e) { throw new IllegalArgumentException("Invalid RE2 expression: " + e.getDescription()); }
                if (compiled.groupCount() < 1) throw new IllegalArgumentException("The expression needs a capturing group");
            }
            this.variable = variable; this.source = source; this.expression = expression; this.pattern = compiled;
        }

        String extract(Exchange response) {
            String headers = response.responseHeaders == null ? "" : response.responseHeaders;
            switch (source) {
                case HEADER:
                    for (String line : headers.split("\r?\n")) { int c = line.indexOf(':'); if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase(expression)) return line.substring(c + 1).trim(); }
                    return null;
                case COOKIE:
                    for (String line : headers.split("\r?\n")) {
                        if (!line.regionMatches(true, 0, "Set-Cookie:", 0, 11)) continue;
                        String pair = line.substring(11).trim().split(";", 2)[0];
                        int eq = pair.indexOf('=');
                        if (eq > 0 && pair.substring(0, eq).trim().equals(expression)) return pair.substring(eq + 1).trim();
                    }
                    return null;
                default:
                    byte[] body = response.responseBody == null ? new byte[0] : response.responseBody;
                    Matcher m = pattern.matcher(headers + "\r\n" + new String(body, 0, Math.min(body.length, 512 * 1024), StandardCharsets.UTF_8));
                    return m.find() ? m.group(1) : null;
            }
        }
    }

    public static final class Step {
        public final URI uri;
        public final String url, protocol, request;
        public final List<Extraction> extractions;
        public Step(String url, String request, String protocol, List<Extraction> extractions) {
            if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) throw new IllegalArgumentException("Macro steps need an http:// or https:// URL");
            try { uri = new URI(url); } catch (java.net.URISyntaxException e) { throw new IllegalArgumentException("Invalid URL: " + url); }
            if (uri.getHost() == null) throw new IllegalArgumentException("Macro URL needs a host");
            if (request == null || request.isEmpty() || request.length() > 64 * 1024) throw new IllegalArgumentException("Macro request must be 1 byte to 64 KiB");
            if (extractions != null && extractions.size() > MAX_EXTRACTIONS) throw new IllegalArgumentException("Use at most " + MAX_EXTRACTIONS + " extractions per step");
            this.url = url; this.request = request; this.protocol = protocol == null ? "AUTO" : protocol;
            this.extractions = extractions == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(extractions));
        }
    }

    public final String name;
    public final List<Step> steps;

    public Macro(String name, List<Step> steps) {
        if (name == null || name.trim().isEmpty() || name.length() > 80) throw new IllegalArgumentException("Macro name must be 1–80 characters");
        if (steps == null || steps.isEmpty() || steps.size() > MAX_STEPS) throw new IllegalArgumentException("A macro has 1–" + MAX_STEPS + " steps");
        java.util.Set<String> defined = new java.util.HashSet<>();
        for (int i = 0; i < steps.size(); i++) {
            java.util.regex.Matcher m = PLACEHOLDER.matcher(steps.get(i).request);
            while (m.find()) if (!defined.contains(m.group(1))) throw new IllegalArgumentException("Step " + (i + 1) + " uses ${sprig:" + m.group(1) + "} before a step defines it");
            for (Extraction e : steps.get(i).extractions) defined.add(e.variable);
        }
        this.name = name.trim(); this.steps = Collections.unmodifiableList(new ArrayList<>(steps));
    }

    /** Variables the macro defines, in step order. */
    public List<String> variables() {
        List<String> out = new ArrayList<>();
        for (Step s : steps) for (Extraction e : s.extractions) if (!out.contains(e.variable)) out.add(e.variable);
        return out;
    }

    /**
     * Runs every step; cookies flow through {@code jar} when given. Fails on the first transport error,
     * error response or missing extraction, so a broken login never silently produces empty values.
     */
    Map<String, String> run(Transport transport, CookieJar jar, SessionRule rule) throws IOException {
        Map<String, String> vars = new LinkedHashMap<>();
        for (int i = 0; i < steps.size(); i++) {
            Step step = steps.get(i);
            if (!rule.inScope(step.uri.getHost())) throw new IOException("Macro step " + (i + 1) + " is outside the rule's hosts");
            RawEdit edit = RawEdit.parse(RequestText.encode(substitute(step.request, vars)));
            edit.syncContentLength();
            if (jar != null) {
                for (Map.Entry<String, String> cookie : jar.values(step.uri, System.currentTimeMillis()).entrySet()) edit.setCookie(cookie.getKey(), cookie.getValue());
            }
            Exchange response = transport.send(step.url, edit.bytes(), step.protocol);
            if (response == null) throw new IOException("Macro step " + (i + 1) + " returned no response");
            if (response.error != null && !response.error.isEmpty()) throw new IOException("Macro step " + (i + 1) + ": " + response.error);
            if (jar != null) jar.update(step.uri, response.responseHeaders, System.currentTimeMillis());
            for (Extraction extraction : step.extractions) {
                String value = extraction.extract(response);
                if (value == null) throw new IOException("Macro step " + (i + 1) + ": " + extraction.variable + " was not found in the response");
                if (value.length() > MAX_VALUE || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) throw new IOException("Macro step " + (i + 1) + ": " + extraction.variable + " is too long or contains a line break");
                vars.put(extraction.variable, value);
            }
        }
        return vars;
    }

    static String substitute(String text, Map<String, String> vars) {
        java.util.regex.Matcher m = PLACEHOLDER.matcher(text);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String value = vars.get(m.group(1));
            m.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(value == null ? m.group() : value));
        }
        m.appendTail(out);
        return out.toString();
    }
}
