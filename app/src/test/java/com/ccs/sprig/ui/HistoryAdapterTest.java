package com.ccs.sprig.ui;
import com.ccs.sprig.core.model.Exchange;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;
public class HistoryAdapterTest {
    @Test public void historySearchIncludesCapturedHeadersBodiesAndFilters(){Exchange e=new Exchange();e.id=1;e.status=200;e.responseHeaders="HTTP/1.1 200 OK\r\nX-Fixture: Found\r\n";e.responseBody="A UTF-8 response café".getBytes(StandardCharsets.UTF_8);assertEquals(1,HistorySearch.filter(List.of(e),"CAFÉ","All").size());assertEquals(1,HistorySearch.filter(List.of(e),"x-fixture","All").size());assertTrue(HistorySearch.filter(List.of(e),"café","HTTPS").isEmpty());e.tls=true;assertEquals(1,HistorySearch.filter(List.of(e),"café","HTTPS").size());assertTrue(HistorySearch.filter(List.of(e),"café","Errors").isEmpty());e.status=500;assertEquals(1,HistorySearch.filter(List.of(e),"café","Errors").size());}
    @Test public void sameIdWithUpdatedContentGetsDiffUpdate(){Exchange before=new Exchange();before.id=1;Exchange after=before.copy();HistoryDiff equal=new HistoryDiff(List.of(before),List.of(after));assertTrue(equal.areItemsTheSame(0,0));assertTrue(equal.areContentsTheSame(0,0));after.responseBody=new byte[]{1};assertFalse(equal.areContentsTheSame(0,0));after=before.copy();after.status=500;assertFalse(new HistoryDiff(List.of(before),List.of(after)).areContentsTheSame(0,0));after.id=2;assertFalse(new HistoryDiff(List.of(before),List.of(after)).areItemsTheSame(0,0));}
}
