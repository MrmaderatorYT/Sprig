package com.ccs.sprig.benchmark;

import java.io.IOException;
import java.net.SocketException;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class FailureDiagnosticTest {
    @Test public void capturesOperationOffsetAndOriginalSocketCauseWithBoundedEvidence(){
        SocketException socket=new SocketException("Invalid argument");StackTraceElement[] frames=new StackTraceElement[20];for(int i=0;i<frames.length;i++)frames[i]=new StackTraceElement("fixture.Class","connect","Fixture.java",123+i);socket.setStackTrace(frames);
        IOException wrapped=new IOException("direct-repeater-post",socket);Map<String,Object> result=FailureDiagnostic.capture("http-worker-1",wrapped,1234);
        assertEquals("http-worker-1",result.get("operation"));assertEquals(1234L,result.get("elapsedMillis"));List<?> causes=(List<?>)result.get("causes");assertEquals(2,causes.size());Map<?,?> underlying=(Map<?,?>)causes.get(1);assertEquals(SocketException.class.getName(),underlying.get("type"));assertEquals("Invalid argument",underlying.get("message"));assertEquals(8,((List<?>)underlying.get("stack")).size());assertEquals(true,underlying.get("stackTruncated"));
    }
    @Test public void boundsMessagesLabelsAndCauseDepth(){
        Throwable error=new IOException("x".repeat(1000));for(int i=0;i<10;i++)error=new IOException("y".repeat(1000),error);
        Map<String,Object> result=FailureDiagnostic.capture("z".repeat(1000),error,-10);assertEquals(80,((String)result.get("operation")).length());assertEquals(0L,result.get("elapsedMillis"));List<?> causes=(List<?>)result.get("causes");assertEquals(3,causes.size());for(Object cause:causes)assertEquals(300,((String)((Map<?,?>)cause).get("message")).length());
    }
}
