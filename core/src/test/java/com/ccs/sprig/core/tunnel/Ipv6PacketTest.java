package com.ccs.sprig.core.tunnel;

import org.junit.Test;
import java.net.InetAddress;
import java.util.Arrays;
import static org.junit.Assert.*;

public class Ipv6PacketTest {
    private byte[] address(String text)throws Exception{return InetAddress.getByName(text).getAddress();}
    @Test public void ipv6TcpAndOddUdpHaveValidPseudoHeaderChecksums()throws Exception{
        byte[] a=address("fd00::2"),b=address("2001:db8::4");
        byte[] tcp=IpPacket.tcp(a,b,1000,443,0xfffffffeL,14,IpPacket.SYN|IpPacket.ACK,32768,new byte[]{7,8,9});
        IpPacket t=IpPacket.parse(tcp,tcp.length);assertNotNull(t);assertEquals(6,t.version);assertArrayEquals(a,t.sourceAddress());assertArrayEquals(b,t.destinationAddress());assertEquals(1200,t.mss);assertEquals(0xfffffffeL,t.sequence);assertEquals(0,independentChecksum(tcp,6));
        byte[] udp=IpPacket.udp(a,b,1000,53,new byte[]{1,2,3});assertNotNull(IpPacket.parse(udp,udp.length));assertEquals(0,independentChecksum(udp,17));udp[50]^=1;assertNull(IpPacket.parse(udp,udp.length));
        byte[] copy=t.sourceAddress();copy[0]=0;assertArrayEquals(a,t.sourceAddress());
    }
    @Test public void boundedDestinationOptionsSupportedButFragmentsRoutingAndZeroUdpChecksumRejected()throws Exception{
        byte[] udp=IpPacket.udp(address("fd00::2"),address("::1"),1234,53,new byte[]{4});byte[] ext=new byte[udp.length+8];System.arraycopy(udp,0,ext,0,40);ext[6]=60;IpPacket.put16(ext,4,udp.length-40+8);ext[40]=17;System.arraycopy(udp,40,ext,48,udp.length-40);assertNotNull(IpPacket.parse(ext,ext.length));
        ext[6]=44;assertNull(IpPacket.parse(ext,ext.length));ext[6]=43;assertNull(IpPacket.parse(ext,ext.length));ext[6]=60;ext[42]=(byte)0x80;assertNull(IpPacket.parse(ext,ext.length));
        udp[46]=udp[47]=0;assertNull(IpPacket.parse(udp,udp.length));
        byte[] scoped=IpPacket.udp(address("fe80::1"),address("::1"),1234,53,new byte[0]);assertNull(IpPacket.parse(scoped,scoped.length));
    }
    @Test public void malformedPrefixesAndExtensionsCannotAllocate()throws Exception{
        byte[] packet=IpPacket.tcp(address("fd00::2"),address("::1"),12,13,1,2,IpPacket.ACK,3000,new byte[0]);for(int i=0;i<packet.length;i++)assertNull(IpPacket.parse(packet,i));
        byte[] ext=new byte[packet.length+264];System.arraycopy(packet,0,ext,0,40);ext[6]=60;IpPacket.put16(ext,4,ext.length-40);ext[40]=6;ext[41]=32;System.arraycopy(packet,40,ext,304,packet.length-40);assertNull(IpPacket.parse(ext,ext.length));
        packet[4]=packet[5]=0;assertNull(IpPacket.parse(packet,packet.length));
    }
    @Test public void icmpv6ErrorsQuoteOriginalAndHaveValidChecksum()throws Exception{
        byte[] request=IpPacket.udp(address("fd00::2"),address("::1"),1234,443,new byte[]{1,2,3});IpPacket p=IpPacket.parse(request,request.length);byte[] error=p.unreachable();assertEquals(58,error[6]);assertEquals(1,error[40]);assertEquals(4,error[41]);assertEquals(0,independentChecksum(error,58));assertArrayEquals(Arrays.copyOf(request,48),Arrays.copyOfRange(error,48,error.length));byte[] mtu=p.tooBig(1280);assertEquals(2,mtu[40]);assertEquals(1280,IpPacket.u32(mtu,44));assertEquals(0,independentChecksum(mtu,58));
    }
    private static int independentChecksum(byte[] packet,int protocol){int sum=protocol+packet.length-40;for(int i=8;i<40;i+=2)sum+=((packet[i]&255)<<8)|(packet[i+1]&255);for(int i=40;i<packet.length;i+=2)sum+=((packet[i]&255)<<8)|(i+1<packet.length?packet[i+1]&255:0);while((sum>>>16)!=0)sum=(sum&65535)+(sum>>>16);return (~sum)&65535;}
}
