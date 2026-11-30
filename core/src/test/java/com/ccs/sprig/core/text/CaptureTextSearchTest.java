package com.ccs.sprig.core.text;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

public class CaptureTextSearchTest {
    @Test public void asciiKmpHandlesRepeatedPrefixesAndEndBoundary(){CaptureTextSearch s=new CaptureTextSearch("aaab");assertTrue(s.containsUtf8("xxAAAAAB".getBytes(StandardCharsets.UTF_8)));assertFalse(s.containsUtf8("aaaacaaa".getBytes(StandardCharsets.UTF_8)));assertTrue(s.contains("AAAAAB"));assertFalse(s.contains("aaac"));assertTrue(new CaptureTextSearch("").containsUtf8(new byte[0]));assertFalse(s.containsUtf8(null));}
    @Test public void asciiNeedleFallsBackForUnicodeLowercaseExpansions(){assertTrue(new CaptureTextSearch("kettle").containsUtf8("KETTLE".getBytes(StandardCharsets.UTF_8)));assertTrue(new CaptureTextSearch("i").containsUtf8("İ".getBytes(StandardCharsets.UTF_8)));assertTrue(new CaptureTextSearch("bk").contains("BK"));assertFalse(new CaptureTextSearch("foo").containsUtf8("Життя".getBytes(StandardCharsets.UTF_8)));}
    @Test public void unicodeQueriesAndCombiningMarksMatchBaseline(){for(String q:new String[]{"CAFÉ","İ","іТТЯ","ος","A\u0301"})for(String value:new String[]{"xxCaféyy","İSTANBUL","Життя","ΟΣ","a\u0301","\ud800broken"}){CaptureTextSearch s=new CaptureTextSearch(q);assertEquals(value.toLowerCase(Locale.ROOT).contains(q.toLowerCase(Locale.ROOT)),s.contains(value));byte[] b=value.getBytes(StandardCharsets.UTF_8);assertEquals(new String(b,StandardCharsets.UTF_8).toLowerCase(Locale.ROOT).contains(q.toLowerCase(Locale.ROOT)),s.containsUtf8(b));}}
    @Test public void malformedUtf8UsesPlatformReplacementSemantics(){byte[] b={(byte)0xc3,0x28,(byte)0x80,'A',(byte)0xe2,(byte)0x82};for(String q:new String[]{"a","�","(�a","x","\u0080"})assertEquals(new String(b,StandardCharsets.UTF_8).toLowerCase(Locale.ROOT).contains(q.toLowerCase(Locale.ROOT)),new CaptureTextSearch(q).containsUtf8(b));}
    @Test public void randomPayloadsAgreeWithDecodedBaseline(){Random random=new Random(80411);for(int run=0;run<300;run++){byte[] b=new byte[random.nextInt(500)];random.nextBytes(b);String decoded=new String(b,StandardCharsets.UTF_8);String q=run%3==0?"aBa":run%3==1?"�":"K";assertEquals(decoded.toLowerCase(Locale.ROOT).contains(q.toLowerCase(Locale.ROOT)),new CaptureTextSearch(q).containsUtf8(b));}}
}
