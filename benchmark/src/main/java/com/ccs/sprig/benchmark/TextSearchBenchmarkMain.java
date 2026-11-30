package com.ccs.sprig.benchmark;

import com.ccs.sprig.core.text.CaptureTextSearch;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/** Standalone host allocation comparison; no network and no captures. Not an Android performance claim. */
public final class TextSearchBenchmarkMain {
    private static volatile int sink;
    private TextSearchBenchmarkMain(){}
    public static void main(String[] args){
        com.sun.management.ThreadMXBean memory=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
        if(!memory.isThreadAllocatedMemorySupported())throw new IllegalStateException("Thread allocation accounting unavailable");memory.setThreadAllocatedMemoryEnabled(true);
        System.out.println("{\"runtime\":\""+System.getProperty("java.runtime.version")+"\",\"bodyBytes\":65536,\"iterations\":1000,\"results\":[");
        byte[] ascii=new byte[65536];Arrays.fill(ascii,(byte)'A');ascii[ascii.length-1]='B';byte[] unicode=ascii.clone();byte[] kelvin="KETTLE".getBytes(StandardCharsets.UTF_8);System.arraycopy(kelvin,0,unicode,unicode.length-kelvin.length,kelvin.length);
        run(memory,"ascii-absent",ascii,"needle",false);System.out.println(',');run(memory,"ascii-end-match",ascii,"aaaaab",false);System.out.println(',');run(memory,"unicode-fallback",unicode,"kettle",true);System.out.println("]}");
    }
    private static void run(com.sun.management.ThreadMXBean memory,String label,byte[] body,String needle,boolean unicode){
        CaptureTextSearch search=new CaptureTextSearch(needle);String normalized=needle.toLowerCase(Locale.ROOT);
        for(int i=0;i<500;i++){sink+=baseline(body,normalized)?1:0;sink+=search.containsUtf8(body)?1:0;}
        if(baseline(body,normalized)!=search.containsUtf8(body))throw new AssertionError("Semantic mismatch");
        long id=Thread.currentThread().getId(),before=memory.getThreadAllocatedBytes(id),start=System.nanoTime();for(int i=0;i<1000;i++)sink+=baseline(body,normalized)?1:0;long baselineNanos=System.nanoTime()-start,baselineBytes=memory.getThreadAllocatedBytes(id)-before;
        before=memory.getThreadAllocatedBytes(id);start=System.nanoTime();for(int i=0;i<1000;i++)sink+=search.containsUtf8(body)?1:0;long candidateNanos=System.nanoTime()-start,candidateBytes=memory.getThreadAllocatedBytes(id)-before;
        System.out.print("{\"case\":\""+label+"\",\"unicodeFallback\":"+unicode+",\"baselineAllocatedBytesPerSearch\":"+baselineBytes/1000.0+",\"candidateAllocatedBytesPerSearch\":"+candidateBytes/1000.0+",\"baselineNsPerSearch\":"+baselineNanos/1000.0+",\"candidateNsPerSearch\":"+candidateNanos/1000.0+"}");
    }
    private static boolean baseline(byte[] body,String needle){return new String(body,StandardCharsets.UTF_8).toLowerCase(Locale.ROOT).contains(needle);}
}
