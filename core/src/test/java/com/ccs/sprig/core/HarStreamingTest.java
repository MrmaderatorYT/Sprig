package com.ccs.sprig.core;

import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.net.CallCancellation;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class HarStreamingTest {
    @Test public void largeBinaryBodyRoundTripsWithoutLargeOutputWritesOrClosingCaller()throws Exception{
        Exchange e=new Exchange();e.url="http://fixture.test/binary";e.method="POST";e.status=200;e.truncated=true;e.error="limited";e.requestBody=new byte[512*1024];for(int i=0;i<e.requestBody.length;i++)e.requestBody[i]=(byte)i;e.responseBody=e.requestBody;
        final boolean[] closed={false};ByteArrayOutputStream output=new ByteArrayOutputStream(){@Override public synchronized void write(byte[] b,int o,int n){assertTrue(n<=8192);super.write(b,o,n);}@Override public void close(){closed[0]=true;}};
        HarExporter.write(List.of(e),output);assertFalse(closed[0]);
        com.google.gson.JsonObject entry=JsonParser.parseString(output.toString(StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonObject("log").getAsJsonArray("entries").get(0).getAsJsonObject();
        assertArrayEquals(e.requestBody,Base64.getDecoder().decode(entry.getAsJsonObject("request").getAsJsonObject("postData").get("text").getAsString()));
        assertArrayEquals(e.responseBody,Base64.getDecoder().decode(entry.getAsJsonObject("response").getAsJsonObject("content").get("text").getAsString()));assertTrue(entry.get("_truncated").getAsBoolean());assertEquals("limited",entry.get("_error").getAsString());
    }
    @Test public void cancellationStopsLargeExportAndKeepsCallerOwnedOutputOpen()throws Exception{
        Exchange e=new Exchange();e.url="http://fixture.test/";e.responseBody=new byte[512*1024];CallCancellation.Token token=new CallCancellation.Token();final boolean[] closed={false};
        ByteArrayOutputStream output=new ByteArrayOutputStream(){@Override public synchronized void write(byte[] b,int o,int n){super.write(b,o,n);if(size()>16000)token.cancel();}@Override public void close(){closed[0]=true;}};
        try(CallCancellation.Scope ignored=CallCancellation.enter(token)){try{HarExporter.write(List.of(e),output);fail("Cancellation must abort the incomplete export");}catch(java.io.InterruptedIOException expected){}}
        assertTrue(output.size()<128*1024);assertFalse(closed[0]);
    }
}
