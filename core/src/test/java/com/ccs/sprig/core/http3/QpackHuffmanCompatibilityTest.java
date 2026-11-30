package com.ccs.sprig.core.http3;

import java.nio.charset.StandardCharsets;
import org.junit.Test;
import tech.kwik.qpack.impl.Huffman;
import static org.junit.Assert.*;

/** Independent RFC7541 Appendix C Huffman literals; QPACK reuses the HPACK Huffman code. */
public class QpackHuffmanCompatibilityTest {
    @Test public void packagedTableDecodesAndEncodesRfcLiterals(){
        check("www.example.com","f1e3c2e5f23a6ba0ab90f4ff");
        check("no-cache","a8eb10649cbf");
        check("custom-key","25a849e95ba97d7f");
        check("custom-value","25a849e95bb8e8b4bf");
    }
    @Test public void completeOctetAlphabetSurvivesPackagedTable(){
        byte[] octets=new byte[256];for(int i=0;i<256;i++)octets[i]=(byte)i;
        assertArrayEquals(octets,Huffman.getInstance().decode(Huffman.getInstance().encode(octets)).getBytes(StandardCharsets.ISO_8859_1));
    }
    private void check(String plain,String encoded){byte[] wire=new byte[encoded.length()/2];for(int i=0;i<wire.length;i++)wire[i]=(byte)Integer.parseInt(encoded.substring(i*2,i*2+2),16);assertEquals(plain,Huffman.getInstance().decode(wire));assertArrayEquals(wire,Huffman.getInstance().encode(plain));}
}
