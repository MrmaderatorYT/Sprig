package com.ccs.sprig.core.sitemap;

import com.ccs.sprig.core.model.Exchange;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class SiteMapTest {
    private static long ids;

    private static Exchange exchange(String method, String url, int status) {
        Exchange e = new Exchange();
        e.id = ++ids; e.timeMillis = e.id; e.method = method; e.url = url; e.status = status;
        e.requestHeaders = method + " / HTTP/1.1\r\nHost: x\r\n\r\n";
        e.responseHeaders = "HTTP/1.1 " + status + " OK\r\nContent-Type: Application/JSON; charset=utf-8\r\n\r\n";
        return e;
    }

    private static SiteMap.Node child(SiteMap.Node parent, String label) {
        for (SiteMap.Node node : parent.children()) if (node.label.equals(label)) return node;
        throw new AssertionError("Missing " + label + " under " + parent.key);
    }

    @Test public void groupsOriginsPathsMethodsStatusesAndParameters() {
        Exchange form = exchange("POST", "https://Example.test/api/login?next=%2Fhome", 302);
        form.requestHeaders = "POST /api/login HTTP/1.1\r\nContent-Type: application/x-www-form-urlencoded\r\n\r\n";
        form.requestBody = "user=a&password=b&user=c".getBytes(StandardCharsets.US_ASCII);
        SiteMap map = SiteMap.build(Arrays.asList(
                exchange("GET", "https://example.test/api/users/17?expand=1&page=2", 200),
                exchange("GET", "https://example.test/api/users/23", 404),
                exchange("DELETE", "https://example.test/api/users/23", 500),
                form,
                exchange("GET", "http://example.test:8080/", 0),
                exchange("TUNNEL", "tls://pinned.test:443", 0),
                exchange("GET", "https://example.test/bad path", 200)));
        assertEquals(2, map.origins().size());
        assertEquals(5, map.exchangeCount()); assertEquals(2, map.skippedCount()); assertFalse(map.truncated());
        Iterator<SiteMap.Node> origins = map.origins().iterator();
        SiteMap.Node plain = origins.next(), secure = origins.next();
        assertEquals("http://example.test:8080", plain.label); assertEquals(1, plain.requests()); assertEquals(1, plain.statusCount(0));
        assertEquals("https://example.test", secure.label); assertEquals(4, secure.subtreeRequests()); assertEquals(0, secure.requests());
        SiteMap.Node users = child(child(child(secure, "api"), "users"), "{number}");
        assertEquals(3, users.requests());
        assertEquals(new HashSet<>(Arrays.asList("GET", "DELETE")), users.methods());
        assertEquals(1, users.statusCount(2)); assertEquals(1, users.statusCount(4)); assertEquals(1, users.statusCount(5));
        assertEquals(new HashSet<>(Arrays.asList("expand", "page")), users.parameters());
        assertEquals(Collections.singleton("application/json"), users.contentTypes());
        assertTrue(users.latestUrl().endsWith("/api/users/23"));
        SiteMap.Node login = child(child(secure, "api"), "login");
        assertEquals(new HashSet<>(Arrays.asList("next", "user", "password")), login.parameters());
        assertEquals(1, login.statusCount(3));
        assertEquals(0, secure.statusCount(2)); assertEquals(1, secure.subtreeStatusCount(2)); assertEquals(1, secure.subtreeStatusCount(3));
        assertEquals(1, secure.subtreeStatusCount(4)); assertEquals(1, secure.subtreeStatusCount(5)); assertEquals(0, secure.subtreeStatusCount(0));
    }

    @Test public void identifierLikeSegmentsShareOneNode() {
        assertEquals("{number}", SiteMap.group("0012345"));
        assertEquals("{uuid}", SiteMap.group("3F2504E0-4F89-11D3-9A0C-0305E82C3301"));
        assertEquals("{hex}", SiteMap.group("d41d8cd98f00b204e9800998ecf8427e"));
        assertEquals("{token}", SiteMap.group("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"));
        assertEquals("index.html", SiteMap.group("index.html"));
        assertEquals("a-rather-long-but-readable-article-slug", SiteMap.group("a-rather-long-but-readable-article-slug"));
        char[] huge = new char[SiteMap.MAX_SEGMENT + 1]; Arrays.fill(huge, 'x');
        assertEquals("{long}", SiteMap.group(new String(huge)));
    }

    @Test public void nodeAndDepthLimitsFoldIntoRetainedAncestorsAndAreFlagged() {
        List<Exchange> many = new ArrayList<>();
        for (int i = 0; i < SiteMap.MAX_NODES + 50; i++) many.add(exchange("GET", "https://bulk.test/section-" + i + "/page", 200));
        SiteMap wide = SiteMap.build(many);
        assertTrue(wide.truncated()); assertEquals(SiteMap.MAX_NODES, wide.nodeCount());
        assertEquals(many.size(), wide.exchangeCount());
        assertEquals(many.size(), wide.origins().iterator().next().subtreeRequests());
        StringBuilder deep = new StringBuilder("https://deep.test");
        for (int i = 0; i < SiteMap.MAX_DEPTH + 5; i++) deep.append("/level").append((char) ('a' + i));
        SiteMap tall = SiteMap.build(Collections.singletonList(exchange("GET", deep.toString(), 200)));
        assertTrue(tall.truncated()); assertEquals(SiteMap.MAX_DEPTH + 1, tall.nodeCount());
    }

    @Test public void parameterNamesAreBoundedPerNode() {
        StringBuilder query = new StringBuilder();
        for (int i = 0; i < SiteMap.MAX_NAMES + 10; i++) query.append("p").append(i).append("=1&");
        SiteMap map = SiteMap.build(Collections.singletonList(exchange("GET", "https://params.test/search?" + query, 200)));
        SiteMap.Node search = child(map.origins().iterator().next(), "search");
        assertEquals(SiteMap.MAX_NAMES, search.parameters().size());
        assertTrue(search.namesTruncated());
    }

    @Test public void rowsFollowExpansionState() {
        SiteMap map = SiteMap.build(Arrays.asList(exchange("GET", "https://rows.test/a/b", 200), exchange("GET", "https://rows.test/c", 200)));
        assertEquals(1, map.rows(Collections.emptySet()).size());
        List<SiteMap.Row> opened = map.rows(new HashSet<>(Arrays.asList("https://rows.test", "https://rows.test/a")));
        assertEquals(Arrays.asList("https://rows.test", "a", "b", "c"),
                Arrays.asList(opened.get(0).node.label, opened.get(1).node.label, opened.get(2).node.label, opened.get(3).node.label));
        assertTrue(opened.get(0).expanded); assertTrue(opened.get(1).expandable); assertFalse(opened.get(2).expandable);
    }
}
