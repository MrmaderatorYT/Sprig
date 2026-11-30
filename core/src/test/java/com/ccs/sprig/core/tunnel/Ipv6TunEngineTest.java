package com.ccs.sprig.core.tunnel;

import org.junit.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

/** Independent real IPv6 loopback sockets, with simulated TUN packets. Does not replace Android VPN acceptance. */
public class Ipv6TunEngineTest {
    private static final TunEngine.SocketProtector PROTECTOR=new TunEngine.SocketProtector(){public boolean protect(Socket s){return true;}public boolean protect(DatagramSocket s){return true;}};
    private byte[] addr(String address)throws Exception{return InetAddress.getByName(address).getAddress();}
    @Test public void tcp6HandshakeAndDataReachNumericLoopback()throws Exception{
        Input in=new Input();Output out=new Output();AtomicReference<Throwable> error=new AtomicReference<>();
        try(ServerSocket server=new ServerSocket(0,1,InetAddress.getByName("::1"));TunEngine engine=new TunEngine(in,out,PROTECTOR,0,false,error::set)){
            server.setSoTimeout(3000);Thread peer=new Thread(()->{try(Socket socket=server.accept()){socket.setSoTimeout(3000);assertEquals(42,socket.getInputStream().read());socket.getOutputStream().write(new byte[]{7,8,9});}catch(Throwable e){error.set(e);}});peer.start();engine.start();byte[] source=addr("fd00::2"),destination=addr("::1");
            in.add(IpPacket.tcp(source,destination,12345,server.getLocalPort(),100,0,IpPacket.SYN,32768,new byte[0]));IpPacket syn=out.packet();assertEquals(IpPacket.SYN|IpPacket.ACK,syn.flags);assertEquals(6,syn.version);
            in.add(IpPacket.tcp(source,destination,12345,server.getLocalPort(),101,(syn.sequence+1)&0xffffffffL,IpPacket.ACK|IpPacket.PSH,32768,new byte[]{42}));IpPacket response;do{response=out.packet();}while(response.payload.length==0);assertArrayEquals(new byte[]{7,8,9},response.payload);assertArrayEquals(source,response.destinationAddress());peer.join(3000);assertNull(error.get());
        }
    }
    @Test public void ipv6UdpFlowKeysKeepFullAddressesSeparate()throws Exception{
        Input in=new Input();Output out=new Output();AtomicReference<Throwable> error=new AtomicReference<>();
        try(DatagramSocket server=new DatagramSocket(new InetSocketAddress(InetAddress.getByName("::1"),0));TunEngine engine=new TunEngine(in,out,PROTECTOR,0,false,error::set)){
            server.setSoTimeout(3000);Thread peer=new Thread(()->{try{for(int i=0;i<2;i++){DatagramPacket p=new DatagramPacket(new byte[100],100);server.receive(p);server.send(new DatagramPacket(p.getData(),p.getLength(),p.getAddress(),p.getPort()));}}catch(Throwable e){error.set(e);}});peer.start();engine.start();byte[] a=addr("fd00::2"),b=addr("fd01::2"),dest=addr("::1");in.add(IpPacket.udp(a,dest,12345,server.getLocalPort(),new byte[]{1}));in.add(IpPacket.udp(b,dest,12345,server.getLocalPort(),new byte[]{2}));IpPacket x=out.packet(),y=out.packet();assertEquals(2,engine.activeUdpFlows());assertFalse(Arrays.equals(x.destinationAddress(),y.destinationAddress()));assertEquals(3,x.payload[0]+y.payload[0]);peer.join(3000);assertNull(error.get());
        }
    }
    @Test public void transparentConnectBracketsIpv6AndPreservesDestination()throws Exception{
        Input in=new Input();Output out=new Output();AtomicReference<String> authority=new AtomicReference<>();AtomicReference<Throwable> error=new AtomicReference<>();
        try(ServerSocket proxy=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"));TunEngine engine=new TunEngine(in,out,PROTECTOR,proxy.getLocalPort(),false,error::set)){
            proxy.setSoTimeout(3000);Thread peer=new Thread(()->{try(Socket socket=proxy.accept()){socket.setSoTimeout(3000);ByteArrayOutputStream bytes=new ByteArrayOutputStream();for(int c;(c=socket.getInputStream().read())>=0;){bytes.write(c);if(bytes.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n"))break;}authority.set(bytes.toString(StandardCharsets.US_ASCII));socket.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".getBytes(StandardCharsets.US_ASCII));assertEquals(9,socket.getInputStream().read());}catch(Throwable e){error.set(e);}});peer.start();engine.start();byte[] src=addr("fd00::2"),dest=addr("2001:db8::40");in.add(IpPacket.tcp(src,dest,12345,443,100,0,IpPacket.SYN,32768,new byte[0]));IpPacket syn=out.packet();in.add(IpPacket.tcp(src,dest,12345,443,101,(syn.sequence+1)&0xffffffffL,IpPacket.ACK,32768,new byte[]{9}));peer.join(3000);assertNull(error.get());assertEquals("CONNECT [2001:db8:0:0:0:0:0:40]:443 HTTP/1.1\r\nHost: [2001:db8:0:0:0:0:0:40]:443\r\nX-Sprig-Transparent: 1\r\n\r\n",authority.get());
        }
    }
    @Test public void oversizedIpv6UdpReturnsPacketTooBigWithoutFlow()throws Exception{
        Input in=new Input();Output out=new Output();try(TunEngine engine=new TunEngine(in,out,PROTECTOR,0,false,e->fail(e.toString()))){engine.start();in.add(IpPacket.udp(addr("fd00::2"),addr("::1"),12345,123,new byte[1453]));byte[] packet=out.next();assertEquals(58,packet[6]);assertEquals(2,packet[40]);assertEquals(0,engine.activeUdpFlows());}
    }
    private static final class Input extends InputStream{final BlockingQueue<byte[]> q=new ArrayBlockingQueue<>(32);volatile boolean closed;void add(byte[] p)throws Exception{assertTrue(q.offer(p,1,TimeUnit.SECONDS));}public int read(){throw new UnsupportedOperationException();}public int read(byte[] buffer)throws IOException{try{byte[] p=q.take();if(closed)return -1;System.arraycopy(p,0,buffer,0,p.length);return p.length;}catch(InterruptedException e){throw new IOException(e);}}public void close(){closed=true;q.offer(new byte[0]);}}
    private static final class Output extends OutputStream{final BlockingQueue<byte[]> q=new ArrayBlockingQueue<>(32);public void write(int b){throw new UnsupportedOperationException();}public void write(byte[] b){assertTrue(q.offer(b.clone()));}byte[] next()throws Exception{byte[] p=q.poll(4,TimeUnit.SECONDS);assertNotNull("Expected packet",p);return p;}IpPacket packet()throws Exception{byte[] p=next();IpPacket parsed=IpPacket.parse(p,p.length);assertNotNull(parsed);return parsed;}}
}
