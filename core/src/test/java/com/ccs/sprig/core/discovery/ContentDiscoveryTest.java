package com.ccs.sprig.core.discovery;

import com.ccs.sprig.core.model.Exchange;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.Test;
import static org.junit.Assert.*;

public class ContentDiscoveryTest {
    @Test public void findsRealEntriesIgnoresSoft404AndRecursesIntoDirectories() {
        Set<String> requested = ConcurrentHashMap.newKeySet();
        List<String> hosts = new CopyOnWriteArrayList<>();
        ContentDiscovery.Config config = new ContentDiscovery.Config("https://fixture.test/app/index.php",
                "GET /app/ HTTP/1.1\r\nHost: fixture.test\r\nCookie: sid=1\r\nContent-Length: 0\r\nIf-None-Match: x\r\n\r\n".getBytes(StandardCharsets.US_ASCII),
                "AUTO", Arrays.asList("admin", "backup", "delete", "logout", "missing", "notes"), Collections.singletonList("bak"), 1, 500, 2, 0);
        assertEquals("https://fixture.test/app/", config.base.toString());
        assertEquals("delete and logout look state-changing", 2, config.skippedUnsafe);
        ContentDiscovery.Report report = new ContentDiscovery().run(config, (url, raw, protocol) -> {
            String text = new String(raw, StandardCharsets.ISO_8859_1);
            hosts.add(text);
            String path = URI.create(url).getRawPath();
            requested.add(path);
            assertTrue("Only the discovery origin is contacted", url.startsWith("https://fixture.test/"));
            switch (path) {
                case "/app/admin": return response(301, "Location: /app/admin/\r\n", "");
                case "/app/admin/": return response(403, "", "Forbidden");
                case "/app/admin/notes": return response(200, "Content-Type: text/plain\r\n", "private notes");
                case "/app/backup.bak": return response(200, "Content-Type: application/octet-stream\r\n", "backup content here");
                default: return response(200, "Content-Type: text/html\r\n", "<html>Welcome to the app home page</html>"); // soft 404
            }
        }, null);
        List<String> found = new ArrayList<>();
        for (ContentDiscovery.Hit hit : report.hits) found.add(URI.create(hit.url).getRawPath());
        assertTrue(found.toString(), found.contains("/app/admin"));
        assertTrue(found.toString(), found.contains("/app/backup.bak"));
        assertTrue(found.toString(), found.contains("/app/admin/notes"));
        assertFalse("Soft 404 pages are not hits", found.contains("/app/missing"));
        assertFalse(requested.contains("/app/delete"));
        assertFalse(requested.contains("/app/logout"));
        for (String raw : hosts) {
            assertTrue(raw.startsWith("GET "));
            assertTrue(raw.contains("Host: fixture.test\r\n"));
            assertTrue("Template headers are reused", raw.contains("Cookie: sid=1"));
            assertFalse(raw.contains("Content-Length"));
            assertFalse(raw.contains("If-None-Match"));
        }
        assertTrue(report.requests <= 500);
        assertEquals(2, report.skippedUnsafe);
    }

    /** Found on a device: a catch-all page that echoes the requested path reported "m" and "admin/admin" as real entries. */
    @Test public void echoingCatchAllPagesAreNotHitsAndDuplicateNamesAreSentOnce() {
        Set<String> paths = ConcurrentHashMap.newKeySet();
        List<String> all = new CopyOnWriteArrayList<>();
        ContentDiscovery.Config config = new ContentDiscovery.Config("http://fixture.test/app/", new byte[0], "AUTO",
                Arrays.asList("m", "admin", "users", "backup", "backup.zip", "notes"), Collections.singletonList("zip"), 1, 500, 2, 0);
        ContentDiscovery.Report report = new ContentDiscovery().run(config, (url, raw, protocol) -> {
            String path = URI.create(url).getRawPath();
            paths.add(path);
            all.add(path);
            switch (path) {
                case "/app/admin": return response(301, "Location: /app/admin/\r\n", "");
                case "/app/admin/": return response(200, "Content-Type: text/html; charset=utf-8\r\n", "<html><h1>Admin index</h1></html>");
                case "/app/admin/users": return response(200, "Content-Type: text/html; charset=utf-8\r\n", "<html><body><h1>Users</h1><p>alice, bob, carol, dave, erin, frank</p></body></html>");
                case "/app/backup.zip": return response(200, "Content-Type: application/zip\r\n", "PK\u0003\u0004 archive");
                default: {
                    String name = path.substring("/app/".length());   // echoes the directory part too, once in the title and once in the text
                    return response(200, "Content-Type: text/html; charset=utf-8\r\n", "<html><title>" + name + "</title><body><h1>Not found</h1><p>No page called " + name + " here.</p></body></html>");
                }
            }
        }, null);
        List<String> found = new ArrayList<>();
        for (ContentDiscovery.Hit hit : report.hits) found.add(URI.create(hit.url).getRawPath());
        assertTrue(found.toString(), found.contains("/app/admin"));
        assertTrue(found.toString(), found.contains("/app/admin/users"));
        assertTrue(found.toString(), found.contains("/app/backup.zip"));
        assertFalse("One-letter names echoed by the catch-all page", found.contains("/app/m"));
        assertFalse("Path echoed in a subdirectory", found.contains("/app/admin/admin"));
        assertFalse(found.contains("/app/admin/m"));
        assertFalse(found.contains("/app/notes"));
        assertEquals("backup + .zip and backup.zip are one request", 1, all.stream().filter("/app/backup.zip"::equals).count());
        assertEquals(found.toString(), 1, found.stream().filter("/app/backup.zip"::equals).count());
    }

    @Test public void budgetIsAHardLimit() {
        ContentDiscovery.Config config = new ContentDiscovery.Config("https://fixture.test/", new byte[0], "AUTO",
                Arrays.asList("a1", "a2", "a3", "a4", "a5", "a6", "a7", "a8", "a9", "b1", "b2", "b3"), Arrays.asList("php", "txt"), 0, 10, 3, 0);
        int[] calls = {0};
        ContentDiscovery.Report report = new ContentDiscovery().run(config, (url, raw, protocol) -> { synchronized (calls) { calls[0]++; } return response(404, "", "nope"); }, null);
        assertTrue(calls[0] <= 10);
        assertTrue(report.budgetReached);
        try { new ContentDiscovery.Config("ftp://fixture.test/", new byte[0], "AUTO", Collections.singletonList("a"), Collections.emptyList(), 0, 10, 1, 0); fail(); } catch (IllegalArgumentException expected) { }
    }

    private static Exchange response(int status, String headers, String body) {
        Exchange e = new Exchange();
        e.status = status;
        e.responseHeaders = "HTTP/1.1 " + status + " X\r\n" + headers + "\r\n";
        e.responseBody = body.getBytes(StandardCharsets.UTF_8);
        return e;
    }
}
