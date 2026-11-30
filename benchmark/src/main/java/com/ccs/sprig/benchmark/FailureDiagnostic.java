package com.ccs.sprig.benchmark;

import java.util.*;

/** Bounded host-benchmark evidence, without request payloads or arbitrary exception serialization. */
final class FailureDiagnostic {
    private FailureDiagnostic(){}
    static Map<String,Object> capture(String operation,Throwable error,long elapsedMillis){
        Map<String,Object> out=new LinkedHashMap<>();out.put("operation",text(operation,80));out.put("elapsedMillis",Math.max(0,elapsedMillis));
        List<Map<String,Object>> causes=new ArrayList<>();Set<Throwable> seen=Collections.newSetFromMap(new IdentityHashMap<>());
        for(Throwable current=error;current!=null&&causes.size()<3&&seen.add(current);current=current.getCause()){
            Map<String,Object> cause=new LinkedHashMap<>();cause.put("type",text(current.getClass().getName(),180));cause.put("message",text(current.getMessage(),300));
            List<String> stack=new ArrayList<>();StackTraceElement[] frames=current.getStackTrace();for(int i=0;i<Math.min(8,frames.length);i++)stack.add(text(frames[i].toString(),180));cause.put("stack",stack);cause.put("stackTruncated",frames.length>8);causes.add(cause);
        }
        out.put("causes",causes);out.put("causeLimit",3);out.put("framesPerCauseLimit",8);return out;
    }
    private static String text(String value,int max){return value==null?"":value.substring(0,Math.min(max,value.length()));}
}
