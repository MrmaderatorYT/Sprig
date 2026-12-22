package com.ccs.sprig.core.session;

import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * One session handling rule: which tools and hosts it covers, whether the shared cookie jar is used and
 * updated, how an invalid session is recognised, the login macro that re-establishes it and the values
 * the macro's variables update in each request. Values never leave the rule's host scope: macro steps
 * must target in-scope hosts and updates are applied only to in-scope requests.
 */
public final class SessionRule {
    public static final int MAX_HOSTS = 20, MAX_UPDATES = 20;
    public enum Tool { REPEATER, INTRUDER, SCANNER, PARAM_MINER, DISCOVERY, SEQUENCER }
    public enum UpdateKind { HEADER, COOKIE, PARAMETER }

    public static final class Update {
        public final UpdateKind kind;
        public final String name, variable;
        public Update(UpdateKind kind, String name, String variable) {
            if (kind == null || name == null || !name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-\\[\\]]{1,100}")) throw new IllegalArgumentException("Update needs a valid name");
            if (variable == null || !variable.matches(Macro.VARIABLE_NAME)) throw new IllegalArgumentException("Update needs a macro variable name");
            this.kind = kind; this.name = name; this.variable = variable;
        }
    }

    public final String name;
    public final boolean enabled, useJar, updateJar, regexMeansValid;
    public final Set<Tool> tools;
    public final List<String> hosts;
    public final String invalidRegex;
    public final Set<Integer> invalidStatuses;
    public final Macro macro;
    public final List<Update> updates;
    final Pattern pattern;

    public SessionRule(String name, boolean enabled, Set<Tool> tools, List<String> hosts, boolean useJar, boolean updateJar,
                       String invalidRegex, boolean regexMeansValid, Set<Integer> invalidStatuses, Macro macro, List<Update> updates) {
        if (name == null || name.trim().isEmpty() || name.length() > 80) throw new IllegalArgumentException("Rule name must be 1–80 characters");
        if (tools == null || tools.isEmpty()) throw new IllegalArgumentException("Choose at least one tool");
        if (hosts == null || hosts.isEmpty() || hosts.size() > MAX_HOSTS) throw new IllegalArgumentException("List 1–" + MAX_HOSTS + " hosts");
        List<String> normalized = new ArrayList<>();
        for (String host : hosts) {
            String h = host == null ? "" : host.trim().toLowerCase(Locale.ROOT);
            if (!h.matches("(\\*\\.)?[a-z0-9]([a-z0-9-]{0,62}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,62}[a-z0-9])?)*|\\[[0-9a-f:.]+\\]")) throw new IllegalArgumentException("Invalid host: " + host);
            if (h.startsWith("*.") && !h.substring(2).contains(".")) throw new IllegalArgumentException("Wildcards need at least two labels: " + host);
            normalized.add(h);
        }
        String regex = invalidRegex == null ? "" : invalidRegex;
        if (regex.length() > 1000) throw new IllegalArgumentException("Expression is limited to 1000 characters");
        try { pattern = regex.isEmpty() ? null : Pattern.compile(regex); }
        catch (PatternSyntaxException e) { throw new IllegalArgumentException("Invalid RE2 expression: " + e.getDescription()); }
        Set<Integer> statuses = new LinkedHashSet<>();
        if (invalidStatuses != null) for (int status : invalidStatuses) { if (status < 100 || status > 599) throw new IllegalArgumentException("Invalid status " + status); statuses.add(status); }
        if (macro != null && pattern == null && statuses.isEmpty()) throw new IllegalArgumentException("A macro needs a way to recognise an invalid session");
        if (updates != null && updates.size() > MAX_UPDATES) throw new IllegalArgumentException("Use at most " + MAX_UPDATES + " updates");
        if (updates != null && !updates.isEmpty() && macro == null) throw new IllegalArgumentException("Updates use macro variables; add a macro");
        if (macro != null) for (Macro.Step step : macro.steps) if (!inScope(normalized, step.uri.getHost())) throw new IllegalArgumentException("Macro step " + step.uri + " is outside the rule's hosts");
        this.name = name.trim(); this.enabled = enabled; this.tools = Collections.unmodifiableSet(EnumSet.copyOf(tools));
        this.hosts = Collections.unmodifiableList(normalized); this.useJar = useJar; this.updateJar = updateJar;
        this.invalidRegex = regex; this.regexMeansValid = regexMeansValid; this.invalidStatuses = Collections.unmodifiableSet(statuses);
        this.macro = macro; this.updates = updates == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(updates));
    }

    public boolean applies(Tool tool, URI uri) { return enabled && tools.contains(tool) && uri != null && inScope(hosts, uri.getHost()); }

    public boolean inScope(String host) { return inScope(hosts, host); }

    static boolean inScope(List<String> hosts, String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        if (h.contains(":") && !h.startsWith("[")) h = "[" + h + "]";
        for (String pattern : hosts) {
            if (pattern.startsWith("*.") ? h.endsWith(pattern.substring(1)) || h.equals(pattern.substring(2)) : h.equals(pattern)) return true;
        }
        return false;
    }

    /** True when the response shows the session is no longer valid. */
    boolean invalid(com.ccs.sprig.core.model.Exchange response) {
        if (response == null || (response.error != null && !response.error.isEmpty())) return false;
        if (invalidStatuses.contains(response.status)) return true;
        if (pattern == null) return false;
        byte[] body = response.responseBody == null ? new byte[0] : response.responseBody;
        String text = (response.responseHeaders == null ? "" : response.responseHeaders) + "\r\n" + new String(body, 0, Math.min(body.length, 64 * 1024), java.nio.charset.StandardCharsets.UTF_8);
        boolean found = pattern.matcher(text).find();
        return regexMeansValid != found;
    }
}
