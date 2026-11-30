package com.ccs.sprig.core.text;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Reusable literal, case-insensitive search with the same ROOT lowercasing semantics as decoded UTF-8. */
public final class CaptureTextSearch {
    private final String needle;
    private final char[] ascii;
    private final int[] failure;
    public CaptureTextSearch(String query){
        if(query==null||query.length()>200)throw new IllegalArgumentException("Search query must be at most 200 characters");
        needle=query.toLowerCase(Locale.ROOT);boolean onlyAscii=true;
        for(int i=0;i<needle.length();i++)if(needle.charAt(i)>127){onlyAscii=false;break;}
        ascii=onlyAscii?needle.toCharArray():null;failure=onlyAscii?new int[ascii.length]:null;
        if(onlyAscii)for(int i=1,j=0;i<ascii.length;i++){while(j>0&&ascii[i]!=ascii[j])j=failure[j-1];if(ascii[i]==ascii[j])j++;failure[i]=j;}
    }
    public boolean containsUtf8(byte[] text){
        if(text==null)return false;if(needle.isEmpty())return true;
        if(ascii==null)return unicode(new String(text,StandardCharsets.UTF_8));
        boolean nonAscii=false;int matched=0;
        for(byte value:text){int c=value&255;if(c>127)nonAscii=true;if(c>='A'&&c<='Z')c+=32;
            while(matched>0&&c!=ascii[matched])matched=failure[matched-1];if(c==ascii[matched]&&++matched==ascii.length)return true;
        }
        // ROOT case folding can turn non-ASCII characters into ASCII (Kelvin sign, dotted I).
        // Decode only after the no-allocation scan misses and such bytes actually exist.
        return nonAscii&&unicode(new String(text,StandardCharsets.UTF_8));
    }
    public boolean contains(String text){
        if(text==null)return false;if(needle.isEmpty())return true;if(ascii==null)return unicode(text);
        boolean nonAscii=false;int matched=0;
        for(int i=0;i<text.length();i++){int c=text.charAt(i);if(c>127)nonAscii=true;if(c>='A'&&c<='Z')c+=32;
            while(matched>0&&c!=ascii[matched])matched=failure[matched-1];if(c==ascii[matched]&&++matched==ascii.length)return true;
        }
        return nonAscii&&unicode(text);
    }
    private boolean unicode(String text){return text.toLowerCase(Locale.ROOT).contains(needle);}
}
