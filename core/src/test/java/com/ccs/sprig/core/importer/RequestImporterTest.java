package com.ccs.sprig.core.importer;
import org.junit.Test;
import static org.junit.Assert.*;
import java.io.IOException;
public class RequestImporterTest {
    @Test public void curlNeverExecutesAndPinsHostToUrl()throws Exception{
        RequestImporter.Request r=RequestImporter.parse("curl 'https://fixture.test/path?q=1' -H 'Host: other.test' -H 'Cookie: a=b' --data-raw 'é'").get(0);
        assertTrue(r.raw.startsWith("POST /path?q=1 HTTP/1.1\r\nHost: fixture.test\r\n"));assertFalse(r.raw.contains("other.test"));assertTrue(r.raw.contains("Content-Length: 2"));assertTrue(r.raw.contains("Cookie: a=b"));
        reject("curl https://fixture.test/ ; touch /tmp/unsafe");reject("curl https://fixture.test/ --data @secret");reject("curl https://fixture.test/ --insecure");reject("curl https://a.test/ https://b.test/");
    }
    @Test public void explicitProtocolIsPreserved()throws Exception{assertEquals("HTTP/3",RequestImporter.parse("curl --http3 https://fixture.test/").get(0).protocol);}
    @Test public void harRoundTripsBinaryPostAndRejectsTruncation()throws Exception{
        String har="{\"log\":{\"entries\":[{\"request\":{\"method\":\"POST\",\"url\":\"http://fixture.test/a\",\"headers\":[],\"postData\":{\"text\":\"AP8=\",\"_encoding\":\"base64\"}}}]}}";
        String raw=RequestImporter.parse(har).get(0).raw;assertTrue(raw.endsWith("\u0000\u00ff"));assertTrue(raw.contains("Content-Length: 2"));
        reject(har.replace("\"request\":","\"_truncated\":true,\"request\":"));reject(har+"{}");
    }
    @Test public void rejectsHeaderInjectionAndOversizeAndDeepUnknownFields()throws Exception{
        reject("curl https://fixture.test/ -H 'X-Test: yes\nInjected: true'");reject("x".repeat(RequestImporter.MAX_INPUT+1));
        reject("{\"unknown\":"+"[".repeat(34)+"1"+"]".repeat(34)+"}");
    }
    @Test public void redactionRemovesSensitiveQueryHeadersAndBody(){
        String safe=RequestRedactor.redact("POST /login?password=secret HTTP/1.1\r\nAuthorization: Bearer secret\r\nCookie: secret\r\nX-Api-Key: secret\r\nContent-Length: 6\r\n\r\nsecret");assertFalse(safe.contains("secret"));assertFalse(safe.contains("Content-Length"));assertTrue(safe.contains("[body omitted"));
    }
    private static void reject(String value)throws Exception{try{RequestImporter.parse(value);fail("Must reject unsafe/incomplete import");}catch(IOException|IllegalStateException expected){}}
}
