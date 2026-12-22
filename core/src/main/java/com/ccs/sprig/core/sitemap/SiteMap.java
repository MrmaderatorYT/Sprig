package com.ccs.sprig.core.sitemap;

import com.ccs.sprig.core.model.Exchange;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Bounded origin/path tree derived from captured history. Purely passive: building it sends nothing.
 * Variable-looking path segments (numbers, UUIDs, long hex or opaque tokens) are grouped so one
 * endpoint with many identifiers stays one node.
 */
public final class SiteMap {
    public static final int MAX_NODES = 4000, MAX_DEPTH = 12, MAX_SEGMENT = 80, MAX_NAMES = 32, MAX_FORM_BODY = 64 * 1024;

    public static final class Node {
        /** Origin such as {@code https://example.com} for roots, otherwise one path segment. */
        public final String label;
        /** Stable identifier: origin followed by the grouped path. */
        public final String key;
        public final int depth;
        final TreeMap<String, Node> children = new TreeMap<>();
        final TreeSet<String> methods = new TreeSet<>(), parameters = new TreeSet<>(), contentTypes = new TreeSet<>();
        final int[] statusClasses = new int[6], subtreeStatusClasses = new int[6];
        int requests, subtreeRequests;
        long latestExchangeId, latestTimeMillis;
        String latestUrl = "";
        boolean namesTruncated;

        Node(String label, String key, int depth) { this.label = label; this.key = key; this.depth = depth; }

        public Collection<Node> children() { return Collections.unmodifiableCollection(children.values()); }
        public Set<String> methods() { return Collections.unmodifiableSet(methods); }
        public Set<String> parameters() { return Collections.unmodifiableSet(parameters); }
        public Set<String> contentTypes() { return Collections.unmodifiableSet(contentTypes); }
        /** Exchanges that ended exactly at this node. */
        public int requests() { return requests; }
        /** Exchanges at this node and everything below it. */
        public int subtreeRequests() { return subtreeRequests; }
        /** Index 0 counts exchanges without a response; 1..5 count 1xx..5xx. */
        public int statusCount(int statusClass) { return statusClasses[statusClass]; }
        /** Same classes as {@link #statusCount}, for this node and everything below it. */
        public int subtreeStatusCount(int statusClass) { return subtreeStatusClasses[statusClass]; }
        public long latestExchangeId() { return latestExchangeId; }
        public String latestUrl() { return latestUrl; }
        public boolean namesTruncated() { return namesTruncated; }
        public boolean isOrigin() { return depth == 0; }
    }

    private final TreeMap<String, Node> origins = new TreeMap<>();
    private int nodes, exchanges, skipped;
    private boolean truncated;

    private SiteMap() { }

    public Collection<Node> origins() { return Collections.unmodifiableCollection(origins.values()); }
    public int nodeCount() { return nodes; }
    /** HTTP exchanges represented in the tree. */
    public int exchangeCount() { return exchanges; }
    /** History entries that are not HTTP exchanges with a parsable URL (tunnels, errors). */
    public int skippedCount() { return skipped; }
    /** True when the node or depth limit folded some paths into their nearest retained ancestor. */
    public boolean truncated() { return truncated; }

    /** @param history any order; cancelled promptly when the calling thread is interrupted (returns a partial, flagged map) */
    public static SiteMap build(List<Exchange> history) {
        SiteMap map = new SiteMap();
        if (history == null) return map;
        for (Exchange exchange : history) {
            if (Thread.currentThread().isInterrupted()) { map.truncated = true; break; }
            if (exchange != null) map.add(exchange);
        }
        return map;
    }

    private void add(Exchange exchange) {
        String url = exchange.url == null ? "" : exchange.url;
        if (!(url.startsWith("http://") || url.startsWith("https://")) || "TUNNEL".equals(exchange.method) || "ERROR".equals(exchange.method)) { skipped++; return; }
        URI uri;
        try { uri = new URI(url); } catch (URISyntaxException invalid) { skipped++; return; }
        if (uri.getHost() == null) { skipped++; return; }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT), host = uri.getHost().toLowerCase(Locale.ROOT);
        boolean defaultPort = uri.getPort() < 0 || uri.getPort() == ("https".equals(scheme) ? 443 : 80);
        String origin = scheme + "://" + host + (defaultPort ? "" : ":" + uri.getPort());
        Node node = origins.get(origin);
        if (node == null) {
            if (nodes >= MAX_NODES) { truncated = true; skipped++; return; }
            node = new Node(origin, origin, 0); origins.put(origin, node); nodes++;
        }
        exchanges++;
        int statusClass = exchange.status >= 100 && exchange.status < 600 ? exchange.status / 100 : 0;
        node.subtreeRequests++; node.subtreeStatusClasses[statusClass]++;
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        int depth = 0, start = 0;
        while (start < path.length()) {
            int end = path.indexOf('/', start);
            if (end < 0) end = path.length();
            if (end > start) {
                if (depth >= MAX_DEPTH) { truncated = true; break; }
                String segment = group(path.substring(start, end));
                Node child = node.children.get(segment);
                if (child == null) {
                    if (nodes >= MAX_NODES) { truncated = true; break; }
                    child = new Node(segment, node.key + "/" + segment, depth + 1);
                    node.children.put(segment, child); nodes++;
                }
                node = child; node.subtreeRequests++; node.subtreeStatusClasses[statusClass]++; depth++;
            }
            start = end + 1;
        }
        node.requests++;
        if (exchange.method != null && !exchange.method.isEmpty() && node.methods.size() < 16) node.methods.add(clip(exchange.method.toUpperCase(Locale.ROOT), 16));
        node.statusClasses[statusClass]++;
        if (exchange.id >= node.latestExchangeId || exchange.timeMillis > node.latestTimeMillis) {
            node.latestExchangeId = exchange.id; node.latestTimeMillis = exchange.timeMillis; node.latestUrl = clip(url, 2048);
        }
        names(node, uri.getRawQuery());
        String requestType = header(exchange.requestHeaders, "content-type").toLowerCase(Locale.ROOT);
        byte[] body = exchange.requestBody;
        if (requestType.startsWith("application/x-www-form-urlencoded") && body != null && body.length > 0 && body.length <= MAX_FORM_BODY)
            names(node, new String(body, java.nio.charset.StandardCharsets.ISO_8859_1));
        String responseType = header(exchange.responseHeaders, "content-type").toLowerCase(Locale.ROOT);
        int semicolon = responseType.indexOf(';');
        if (semicolon >= 0) responseType = responseType.substring(0, semicolon).trim();
        if (!responseType.isEmpty() && node.contentTypes.size() < 8) node.contentTypes.add(clip(responseType, 64));
    }

    private static void names(Node node, String encodedPairs) {
        if (encodedPairs == null || encodedPairs.isEmpty()) return;
        int start = 0, seen = 0;
        while (start < encodedPairs.length() && seen++ < 256) {
            int end = encodedPairs.indexOf('&', start);
            if (end < 0) end = encodedPairs.length();
            int equals = encodedPairs.indexOf('=', start);
            String name = encodedPairs.substring(start, equals >= start && equals < end ? equals : end);
            if (!name.isEmpty()) {
                if (node.parameters.size() >= MAX_NAMES && !node.parameters.contains(clip(name, 64))) node.namesTruncated = true;
                else node.parameters.add(clip(name, 64));
            }
            start = end + 1;
        }
        if (start < encodedPairs.length()) node.namesTruncated = true;
    }

    /** Groups identifier-like segments so per-object URLs share one node. */
    static String group(String segment) {
        if (segment.matches("[0-9]{1,24}")) return "{number}";
        if (segment.matches("(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) return "{uuid}";
        if (segment.matches("(?i)[0-9a-f]{16,}")) return "{hex}";
        if (segment.length() > MAX_SEGMENT) return "{long}";
        if (segment.length() >= 24 && segment.matches("[A-Za-z0-9_~.=-]+") && segment.matches(".*[0-9].*") && segment.matches(".*[A-Za-z].*") && !segment.contains(".")) return "{token}";
        return segment;
    }

    private static String header(String head, String name) {
        if (head == null) return "";
        int start = 0;
        while (start < head.length()) {
            int end = head.indexOf('\n', start);
            if (end < 0) end = head.length();
            int colon = head.indexOf(':', start);
            if (colon > start && colon < end && colon - start == name.length() && head.regionMatches(true, start, name, 0, name.length()))
                return head.substring(colon + 1, end).trim();
            start = end + 1;
        }
        return "";
    }

    private static String clip(String value, int max) { return value.length() <= max ? value : value.substring(0, max); }

    /** One visible row of the expanded tree, in display order. */
    public static final class Row {
        public final Node node; public final boolean expanded, expandable;
        Row(Node node, boolean expanded) { this.node = node; this.expanded = expanded; this.expandable = !node.children.isEmpty(); }
    }

    /** Depth-first rows for the nodes whose keys are in {@code expandedKeys}; origins are always listed. */
    public List<Row> rows(Set<String> expandedKeys) {
        List<Row> rows = new ArrayList<>();
        for (Node origin : origins.values()) append(rows, origin, expandedKeys);
        return rows;
    }

    private static void append(List<Row> rows, Node node, Set<String> expandedKeys) {
        boolean expanded = !node.children.isEmpty() && expandedKeys != null && expandedKeys.contains(node.key);
        rows.add(new Row(node, expanded));
        if (expanded) for (Node child : node.children.values()) append(rows, child, expandedKeys);
    }
}
