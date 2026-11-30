package com.ccs.sprig.core.scanner;

import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.proxy.HttpCodec;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import static org.junit.Assert.*;

/** Deterministic vulnerable/negative transports; no external targets or actual SQL interpreter. */
public final class ScannerQualityCorpusTest {
    @Test public void sqlErrorCorpusRequiresRepeatableSignatureAndStableBaseline()throws Exception{
        for(String mode:new String[]{"repeatable","once","dynamic-baseline","generic-error","truncated"}){
            AtomicInteger ids=new AtomicInteger(),quotes=new AtomicInteger(),baselines=new AtomicInteger();
            ScanReport report=new ScanEngine((url,raw)->{
                String input=value(url),body="normal";boolean quote=input.endsWith("'");
                if(quote){int n=quotes.incrementAndGet();if(!mode.equals("once")||n==1)body=mode.equals("generic-error")?"Internal server error":"You have an error in your SQL syntax";}
                else if(input.equals("base")&&mode.equals("dynamic-baseline"))body+=" revision "+baselines.incrementAndGet();
                Exchange response=response(ids.incrementAndGet(),url,200,"",body);response.truncated=mode.equals("truncated")&&quote;return response;
            }).run(config("sql-error"),null);
            Finding f=find(report,"sql-error-differential");assertEquals(mode,mode.equals("repeatable"),f!=null);
            if(f!=null){assertEquals(5,f.evidenceExchangeIds.size());assertEquals("Tentative",f.confidence);}
            if(mode.equals("truncated"))assertFalse(report.errors.isEmpty());
        }
    }
    @Test public void redirectCorpusRejectsOneOffAndCachedMarkers()throws Exception{
        for(String mode:new String[]{"repeatable","once","cached"}){
            AtomicInteger ids=new AtomicInteger(),probes=new AtomicInteger();AtomicReference<String> first=new AtomicReference<>();
            ScanReport report=new ScanEngine((url,raw)->{
                String q=value(url);String location="";int status=200;
                if(q.startsWith("https://sprig-")){
                    int n=probes.incrementAndGet();first.compareAndSet(null,q);
                    if(!mode.equals("once")||n==1){status=302;location=mode.equals("cached")?first.get():q;}
                }
                return response(ids.incrementAndGet(),url,status,location.isEmpty()?"":"Location: "+location+"\r\n","");
            }).run(config("redirect"),null);
            Finding f=find(report,"external-redirect");assertEquals(mode,mode.equals("repeatable"),f!=null);
            if(f!=null)assertEquals(4,f.evidenceExchangeIds.size());
        }
    }
    @Test public void crlfCorpusRequiresFreshHeaderValueAndControl()throws Exception{
        for(String mode:new String[]{"repeatable","once","cached","body-only"}){
            AtomicInteger ids=new AtomicInteger(),probes=new AtomicInteger();AtomicReference<String> first=new AtomicReference<>();
            ScanReport report=new ScanEngine((url,raw)->{
                String q=value(url),header="";int at=q.indexOf("\r\nX-Sprig-Probe: ");
                if(at>=0){String token=q.substring(at+17);int n=probes.incrementAndGet();first.compareAndSet(null,token);
                    if(!mode.equals("body-only")&&(!mode.equals("once")||n==1))header="X-Sprig-Probe: "+(mode.equals("cached")?first.get():token)+"\r\n";
                }
                return response(ids.incrementAndGet(),url,200,header,q);
            }).run(config("crlf"),null);
            assertEquals(mode,mode.equals("repeatable"),find(report,"response-header-injection")!=null);
        }
    }
    @Test public void corsRejectsMismatchedStatusAndTruncatedEvidence()throws Exception{
        for(String mode:new String[]{"repeatable","status","truncated"}){
            AtomicInteger ids=new AtomicInteger();ScanReport report=new ScanEngine((url,raw)->{
                String origin=HttpCodec.parseEditedRequest(raw).header("Origin");Exchange e=response(ids.incrementAndGet(),url,origin!=null&&mode.equals("status")?403:200,origin==null?"":"Access-Control-Allow-Origin: "+origin+"\r\nAccess-Control-Allow-Credentials: true\r\n","ok");e.truncated=origin!=null&&mode.equals("truncated");return e;
            }).run(config("cors"),null);
            assertEquals(mode,mode.equals("repeatable"),find(report,"cors-reflected-credentials")!=null);
        }
    }
    @Test public void truncatedExtendedProbesDoNotProduceActiveObservations()throws Exception{
        for(String check:new String[]{"host-header","methods","oast"}){
            ScanConfig config=config(check);config.collaboratorPayload="https://private-oast.fixture.test";AtomicInteger ids=new AtomicInteger();
            ScanReport report=new ScanEngine((url,raw)->{int id=ids.incrementAndGet();HttpCodec.Message request=HttpCodec.parseEditedRequest(raw);String forwarded=request.header("X-Forwarded-Host");Exchange e=response(id,url,200,"Allow: GET, TRACE\r\n",forwarded==null?"normal":forwarded);e.truncated=id>1;return e;}).run(config,null);
            assertTrue(check,report.findings.isEmpty());assertFalse(check,report.errors.isEmpty());
        }
    }
    @Test public void partialBudgetNeverPromotesAnUnretestedSqlLead()throws Exception{
        ScanConfig config=config("sql-error");config.maxRequests=3;AtomicInteger ids=new AtomicInteger();
        ScanReport report=new ScanEngine((url,raw)->response(ids.incrementAndGet(),url,200,"",value(url).endsWith("'")?"You have an error in your SQL syntax":"normal")).run(config,null);
        assertEquals("Request budget reached",report.state);assertNull(find(report,"sql-error-differential"));assertEquals(3,report.requests);
    }
    @Test public void manualReviewDoesNotRewriteConfidenceOrEvidenceAndExportsCarryIt()throws Exception{
        Finding initial=new Finding(7,"sql-error-differential","Medium","Tentative","Lead","Review required","https://fixture.test/?id=1","query:id","safe",10,11,12);
        ScanReport before=new ScanReport("https://fixture.test/","Completed",0,1,3,1,Collections.singletonList(initial),Collections.emptyList(),Collections.emptyList());
        ScanReport after=before.withReview(7,Finding.Review.FALSE_POSITIVE);Finding reviewed=after.findings.get(0);
        assertEquals(Finding.Review.UNREVIEWED,before.findings.get(0).review);assertEquals(Finding.Review.FALSE_POSITIVE,reviewed.review);assertEquals("Tentative",reviewed.confidence);assertEquals(initial.evidenceExchangeIds,reviewed.evidenceExchangeIds);assertEquals(initial.fingerprint,reviewed.fingerprint);assertEquals("CWE-89",reviewed.cwe);
        Finding confirmed=reviewed.withReview(Finding.Review.CONFIRMED);assertEquals("Tentative",confirmed.confidence);
        Finding another=new Finding(8,"sql-error-differential","Medium","Tentative","Lead","Review required","https://fixture.test/?id=2","query:id","safe",10,11);assertNotEquals(initial.fingerprint,another.fingerprint);
        ByteArrayOutputStream json=new ByteArrayOutputStream();after.writeJson(json);JsonObject serialized=JsonParser.parseString(json.toString("UTF-8")).getAsJsonObject().getAsJsonArray("findings").get(0).getAsJsonObject();assertEquals("FALSE_POSITIVE",serialized.get("review").getAsString());assertEquals("CWE-89",serialized.get("cwe").getAsString());assertTrue(serialized.get("remediation").getAsString().contains("parameterized"));
        ByteArrayOutputStream html=new ByteArrayOutputStream(),csv=new ByteArrayOutputStream();after.writeHtml(html);after.writeCsv(csv);assertTrue(html.toString("UTF-8").contains("FALSE_POSITIVE"));assertTrue(csv.toString("UTF-8").contains(reviewed.fingerprint));
        try{before.withReview(999,Finding.Review.CONFIRMED);fail();}catch(IllegalArgumentException expected){}
    }
    private static ScanConfig config(String check){ScanConfig c=new ScanConfig("https://fixture.test/?next=base");c.crawl=false;c.delayMillis=200;c.enabledChecks.clear();c.enabledChecks.add(check);return c;}
    private static Finding find(ScanReport report,String check){for(Finding f:report.findings)if(f.checkId.equals(check))return f;return null;}
    private static String value(String url)throws java.io.IOException{String query=URI.create(url).getRawQuery();return URLDecoder.decode(query.substring(query.indexOf('=')+1),"UTF-8");}
    private static Exchange response(long id,String url,int status,String headers,String body){Exchange e=new Exchange();e.id=id;e.url=url;e.status=status;e.responseHeaders="HTTP/1.1 "+status+" Fixture\r\nContent-Type: text/html\r\n"+headers;e.responseBody=body.getBytes(StandardCharsets.UTF_8);return e;}
}
