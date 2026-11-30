package com.ccs.sprig.ui;
import org.junit.Test;
import static org.junit.Assert.*;
public class RepeaterWorkspaceTest {
    @Test public void requestResponsesRemainWithOriginatingTab(){RepeaterWorkspace w=new RepeaterWorkspace();long a=w.add("A","https://a.test/","a","AUTO"),b=w.add("B","https://b.test/","b","HTTP/2");w.response(a,"response A","200");assertEquals(b,w.current().id);assertEquals("",w.current().response);w.select(a);assertEquals("response A",w.current().response);w.bookmark(a);assertTrue(w.current().bookmarked);w.close(a);assertEquals(b,w.current().id);}
    @Test public void historyIsBoundedAndSnapshotsAreImmutable(){RepeaterWorkspace w=new RepeaterWorkspace();long id=w.add("A","https://a.test/","request0","AUTO");for(int i=0;i<20;i++){w.update(id,"https://a.test/","request"+i,"AUTO");w.checkpoint(id);}assertEquals(8,w.current().revisions.size());assertEquals("request19",w.current().revisions.get(0).raw);w.update(id,"https://a.test/","new","AUTO");assertEquals("request19",w.current().revisions.get(0).raw);}
    @Test public void limitsRejectWithoutDestroyingCurrentDraft(){RepeaterWorkspace w=new RepeaterWorkspace();long id=w.add("A","https://a.test/","request","AUTO");try{w.update(id,"https://a.test/","x".repeat(1024*1024+1),"AUTO");fail();}catch(IllegalArgumentException expected){}assertEquals("request",w.current().raw);for(int i=1;i<8;i++)w.add("tab","https://a.test/","small","AUTO");try{w.add("ninth","https://a.test/","small","AUTO");fail();}catch(IllegalArgumentException expected){}assertEquals(8,w.tabs().size());}
}
