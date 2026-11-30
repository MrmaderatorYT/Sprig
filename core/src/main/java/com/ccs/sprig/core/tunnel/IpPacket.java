package com.ccs.sprig.core.tunnel;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;

/** Bounded IPv4/IPv6 TCP/UDP codec. Fragments and unsupported extension semantics are dropped before allocation. */
public final class IpPacket {
    public static final int TCP = 6, UDP = 17;
    public static final int FIN = 1, SYN = 2, RST = 4, PSH = 8, ACK = 16;
    /** Legacy IPv4 address integers are zero for IPv6; routing must use the byte-address accessors. */
    public final int source, destination;
    public final int protocol, sourcePort, destinationPort, flags, window, mss;
    public final long sequence, acknowledgement;
    public final int version;
    private final byte[] sourceAddress,destinationAddress;
    public final byte[] payload;
    final byte[] original;

    private IpPacket(byte[] bytes, byte[] source, byte[] destination, int protocol, int sourcePort,
                     int destinationPort, int flags, int window, int mss, long sequence,
                     long acknowledgement, byte[] payload) {
        this.original = bytes;
        this.version=source.length==16?6:4;this.sourceAddress=source;this.destinationAddress=destination;
        this.source=version==4?i32(source,0):0;this.destination=version==4?i32(destination,0):0;this.protocol=protocol;
        this.sourcePort = sourcePort; this.destinationPort = destinationPort;
        this.flags = flags; this.window = window; this.mss = mss;
        this.sequence = sequence; this.acknowledgement = acknowledgement; this.payload = payload;
    }

    public static IpPacket parse(byte[] data,int length) {
        if(data==null||length<1||length>data.length)return null;
        int version=(data[0]>>>4)&15;if(version==6)return parse6(data,length);if(version!=4||length<20)return null;
        int ihl=(data[0]&15)*4,total=u16(data,2);
        if(ihl<20||ihl>length||total<ihl||total>length||(u16(data,6)&0x3fff)!=0||checksum(data,0,ihl,0)!=0)return null;
        return transport(data,ihl,total,data[9]&255,Arrays.copyOfRange(data,12,16),Arrays.copyOfRange(data,16,20));
    }
    private static IpPacket parse6(byte[] data,int length){
        if(length<40)return null;int size=u16(data,4),total=40+size;if(size==0||total>length)return null;
        byte[] source=Arrays.copyOfRange(data,8,24),destination=Arrays.copyOfRange(data,24,40);
        // Scoped/multicast, unspecified and mapped addresses require routing semantics not provided by this bridge.
        if(!valid6(source)||!valid6(destination))return null;
        int next=data[6]&255,offset=40,count=0,extensionBytes=0;
        while(next==0||next==60){
            if(++count>8||next==0&&offset!=40||offset+2>total)return null;
            int sizeBytes=((data[offset+1]&255)+1)*8;if(offset+sizeBytes>total||(extensionBytes+=sizeBytes)>256)return null;
            for(int i=offset+2;i<offset+sizeBytes;){int kind=data[i]&255;if(kind==0){i++;continue;}if(i+2>offset+sizeBytes)return null;int n=data[i+1]&255;if(i+2+n>offset+sizeBytes||(kind&0xc0)!=0)return null;i+=2+n;}
            next=data[offset]&255;offset+=sizeBytes;
        }
        // Routing, fragments (including atomic), AH/ESP, jumbograms and ICMPv6 are unsupported: drop, never bypass.
        return transport(data,offset,total,next,source,destination);
    }
    private static boolean valid6(byte[] a){boolean zero=true;for(byte b:a)zero&=b==0;if(zero||(a[0]&255)==255||(a[0]&255)==254&&(a[1]&0xc0)==0x80)return false;boolean mapped=true;for(int i=0;i<10;i++)mapped&=a[i]==0;return !(mapped&&a[10]==(byte)255&&a[11]==(byte)255);}
    private static IpPacket transport(byte[] data,int offset,int total,int protocol,byte[] source,byte[] destination){
        int size=total-offset;if(protocol==TCP){
            if(size<20||checksum(data,offset,size,pseudo(source,destination,TCP,size))!=0)return null;
            int header=((data[offset+12]&255)>>>4)*4;if(header<20||header>size)return null;int mss=1200;
            for(int i=offset+20;i<offset+header;){int type=data[i]&255;if(type==0)break;if(type==1){i++;continue;}if(i+1>=offset+header)return null;int n=data[i+1]&255;if(n<2||i+n>offset+header)return null;if(type==2&&n==4)mss=Math.max(256,Math.min(1460,u16(data,i+2)));i+=n;}
            return new IpPacket(Arrays.copyOf(data,offset+8),source,destination,TCP,u16(data,offset),u16(data,offset+2),data[offset+13]&255,u16(data,offset+14),mss,u32(data,offset+4),u32(data,offset+8),Arrays.copyOfRange(data,offset+header,total));
        }
        if(protocol==UDP){
            if(size<8)return null;int n=u16(data,offset+4);if(n<8||n>size||source.length==16&&n!=size)return null;
            int sum=u16(data,offset+6);if(source.length==16&&sum==0||sum!=0&&checksum(data,offset,n,pseudo(source,destination,UDP,n))!=0)return null;
            return new IpPacket(Arrays.copyOf(data,offset+8),source,destination,UDP,u16(data,offset),u16(data,offset+2),0,0,0,0,0,Arrays.copyOfRange(data,offset+8,offset+n));
        }return null;
    }
    public static byte[] tcp(int source,int destination,int sourcePort,int destinationPort,long sequence,long acknowledgement,int flags,int window,byte[] data){return tcp(bytes(source),bytes(destination),sourcePort,destinationPort,sequence,acknowledgement,flags,window,data);}
    public static byte[] tcp(byte[] source,byte[] destination,int sourcePort,int destinationPort,long sequence,long acknowledgement,int flags,int window,byte[] data){
        int header=(flags&SYN)!=0?24:20;byte[] packet=ip(source,destination,TCP,header+data.length);int o=source.length==16?40:20;
        put16(packet,o,sourcePort);put16(packet,o+2,destinationPort);put32(packet,o+4,sequence);put32(packet,o+8,acknowledgement);packet[o+12]=(byte)((header/4)<<4);packet[o+13]=(byte)flags;put16(packet,o+14,Math.max(0,Math.min(65535,window)));
        if(header==24){packet[o+20]=2;packet[o+21]=4;put16(packet,o+22,1200);}System.arraycopy(data,0,packet,o+header,data.length);put16(packet,o+16,checksum(packet,o,header+data.length,pseudo(source,destination,TCP,header+data.length)));return packet;
    }
    public static byte[] udp(int source,int destination,int sourcePort,int destinationPort,byte[] data){return udp(bytes(source),bytes(destination),sourcePort,destinationPort,data);}
    public static byte[] udp(byte[] source,byte[] destination,int sourcePort,int destinationPort,byte[] data){
        byte[] packet=ip(source,destination,UDP,8+data.length);int o=source.length==16?40:20;put16(packet,o,sourcePort);put16(packet,o+2,destinationPort);put16(packet,o+4,8+data.length);System.arraycopy(data,0,packet,o+8,data.length);int sum=checksum(packet,o,8+data.length,pseudo(source,destination,UDP,8+data.length));put16(packet,o+6,sum==0?65535:sum);return packet;
    }
    public byte[] unreachable(){
        boolean v6=version==6;int quote=original.length,o=v6?40:20;byte[] packet=ip(destinationAddress,sourceAddress,v6?58:1,8+quote);packet[o]=(byte)(v6?1:3);packet[o+1]=(byte)(v6?4:3);System.arraycopy(original,0,packet,o+8,quote);put16(packet,o+2,checksum(packet,o,8+quote,v6?pseudo(destinationAddress,sourceAddress,58,8+quote):0));return packet;
    }
    public byte[] tooBig(int mtu){
        if(version!=6)throw new IllegalStateException("IPv6 required");int quote=original.length;byte[] packet=ip(destinationAddress,sourceAddress,58,8+quote);packet[40]=2;put32(packet,44,Math.max(1280,mtu));System.arraycopy(original,0,packet,48,quote);put16(packet,42,checksum(packet,40,8+quote,pseudo(destinationAddress,sourceAddress,58,8+quote)));return packet;
    }
    private static byte[] ip(byte[] source,byte[] destination,int protocol,int size){
        if(source==null||destination==null||source.length!=destination.length||source.length!=4&&source.length!=16||size<0||size>65535-(source.length==4?20:0))throw new IllegalArgumentException("IP address family or payload size");
        if(source.length==4)return ipv4(i32(source,0),i32(destination,0),protocol,size);
        byte[] packet=new byte[40+size];packet[0]=0x60;put16(packet,4,size);packet[6]=(byte)protocol;packet[7]=64;System.arraycopy(source,0,packet,8,16);System.arraycopy(destination,0,packet,24,16);return packet;
    }
    public byte[] sourceAddress(){return sourceAddress.clone();}
    public byte[] destinationAddress(){return destinationAddress.clone();}
    public String sourceText(){return address(sourceAddress);}
    public String destinationText(){return address(destinationAddress);}
    public static String address(byte[] address){try{return InetAddress.getByAddress(address).getHostAddress();}catch(UnknownHostException impossible){throw new IllegalArgumentException(impossible);}}
    private static byte[] bytes(int value){byte[] b=new byte[4];put32(b,0,value&0xffffffffL);return b;}
    static int pseudo(byte[] source,byte[] destination,int protocol,int length){
        int sum=protocol+length;for(int i=0;i<source.length;i+=2)sum+=u16(source,i)+u16(destination,i);return sum;
    }
    private static byte[] ipv4(int source,int destination,int protocol,int size) {
        byte[] packet=new byte[20+size];
        packet[0]=0x45; put16(packet,2,packet.length); packet[6]=0x40; packet[8]=64; packet[9]=(byte)protocol;
        put32(packet,12,source&0xffffffffL); put32(packet,16,destination&0xffffffffL);
        put16(packet,10,checksum(packet,0,20,0));
        return packet;
    }

    public static String address(int address) {
        return ((address>>>24)&255)+"."+((address>>>16)&255)+"."+((address>>>8)&255)+"."+(address&255);
    }
    public static int address(String address) throws UnknownHostException {
        byte[] bytes=InetAddress.getByName(address).getAddress();
        if(bytes.length!=4) throw new UnknownHostException("IPv4 required");
        return i32(bytes,0);
    }
    static int pseudo(int source,int destination,int protocol,int length) {
        return (source>>>16)+(source&65535)+(destination>>>16)+(destination&65535)+protocol+length;
    }
    public static int checksum(byte[] data,int offset,int length,int initial) {
        long sum=initial&0xffffffffL;
        int end=offset+length;
        for(int i=offset;i<end;i+=2) sum+=((data[i]&255)<<8)+(i+1<end ? data[i+1]&255:0);
        while((sum>>>16)!=0) sum=(sum&65535)+(sum>>>16);
        return (int)(~sum)&65535;
    }
    static int u16(byte[] b,int o) { return ((b[o]&255)<<8)|(b[o+1]&255); }
    static int i32(byte[] b,int o) { return (b[o]<<24)|((b[o+1]&255)<<16)|((b[o+2]&255)<<8)|(b[o+3]&255); }
    static long u32(byte[] b,int o) { return i32(b,o)&0xffffffffL; }
    static void put16(byte[] b,int o,int v) { b[o]=(byte)(v>>>8); b[o+1]=(byte)v; }
    static void put32(byte[] b,int o,long v) { b[o]=(byte)(v>>>24); b[o+1]=(byte)(v>>>16); b[o+2]=(byte)(v>>>8); b[o+3]=(byte)v; }
}
