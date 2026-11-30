package com.ccs.sprig.core.http3;

import com.ccs.sprig.core.InterceptController;
import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.model.SessionStore;
import com.ccs.sprig.core.proxy.CertificateAuthority;
import com.ccs.sprig.core.proxy.HttpCodec;
import com.ccs.sprig.core.proxy.ProxyServer;
import com.ccs.sprig.core.tunnel.IpPacket;
import java.io.Closeable;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.ClassRule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** A real UDP boundary simulates TUN packet translation; both sides negotiate QUIC/TLS/H3. */
public class Http3GatewayTest {
    @ClassRule public static TemporaryFolder temporary=new TemporaryFolder();
    private static CertificateAuthority originCa;
    private static synchronized CertificateAuthority origin() throws Exception {if(originCa==null)originCa=new CertificateAuthority(temporary.newFolder());return originCa;}
    private static KeyStore trust(CertificateAuthority authority) throws Exception {
        KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());trust.load(null);
        trust.setCertificateEntry("root",java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(new java.io.ByteArrayInputStream(authority.certificateDer())));return trust;
    }
    private static HttpCodec.Message request() {HttpCodec.Message m=new HttpCodec.Message();m.startLine="POST /gateway HTTP/1.1";m.body=new byte[]{0,13,10,1,(byte)255};m.set("Content-Length","5");return m;}
    @Test(timeout=30000) public void originalDestinationAndH3ProtocolSurviveFullMitmPath() throws Exception {
        try(Fixture fixture=new Fixture(true)) {
            HttpCodec.Message response=fixture.execute(trust(fixture.proxy.getAuthority()),request());
            assertEquals(200,response.status());assertArrayEquals(request().body,response.body);fixture.awaitHistory();
            Exchange exchange=fixture.store.snapshot().get(0);assertEquals("HTTP/3",exchange.protocol);assertEquals("HTTP/3",exchange.upstreamProtocol);
            assertTrue(exchange.url.contains("localhost:"+fixture.port()+"/gateway"));assertNull(fixture.failure.get());
        }
    }
    @Test(timeout=30000) public void ipv6OriginalDestinationSurvivesFullMitmPath() throws Exception {
        try(Fixture fixture=new Fixture(true,true)) {
            HttpCodec.Message response=fixture.execute(trust(fixture.proxy.getAuthority()),request());
            assertEquals(200,response.status());assertArrayEquals(request().body,response.body);fixture.awaitHistory();
            assertEquals("HTTP/3",fixture.store.snapshot().get(0).upstreamProtocol);assertNull(fixture.failure.get());
        }
    }
    @Test(timeout=30000) public void disabledMitmPreservesOriginCaEndToEnd() throws Exception {
        try(Fixture fixture=new Fixture(false)) {
            assertEquals(200,fixture.execute(trust(origin()),request()).status());
            assertEquals(0,fixture.store.size());assertNull(fixture.failure.get());
        }
    }
    @Test(timeout=30000) public void interceptedH3RequestCanBeEditedBeforeOriginDispatch() throws Exception {
        try(Fixture fixture=new Fixture(true)) {
            fixture.intercept.setEnabled(true);
            CompletableFuture<HttpCodec.Message> response=CompletableFuture.supplyAsync(()->{try{return fixture.execute(trust(fixture.proxy.getAuthority()),request());}catch(Exception e){throw new RuntimeException(e);}});
            long limit=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(fixture.intercept.pending().isEmpty()&&System.nanoTime()<limit)Thread.sleep(10);
            assertFalse(fixture.intercept.pending().isEmpty());InterceptController.Pending pending=fixture.intercept.pending().get(0);
            String edited=new String(pending.rawRequest,StandardCharsets.ISO_8859_1).replace("/gateway","/edited");
            fixture.intercept.forward(pending.id,edited.getBytes(StandardCharsets.ISO_8859_1));
            assertEquals(200,response.get(10,TimeUnit.SECONDS).status());fixture.awaitHistory();assertTrue(fixture.store.snapshot().get(0).url.endsWith("/edited"));
        }
    }
    @Test(timeout=45000) public void sequentialConnectionsReleaseGatewaySlotsBeforeIdleTimeout()throws Exception{
        try(Fixture fixture=new Fixture(true)){
            for(int i=0;i<6;i++){
                HttpCodec.Message request=request();assertArrayEquals(request.body,fixture.execute(trust(fixture.proxy.getAuthority()),request).body);
                long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(fixture.gateway.activeFlows()!=0&&System.nanoTime()<until)Thread.sleep(10);
                assertEquals("Closed QUIC connection must release its gateway flow",0,fixture.gateway.activeFlows());
            }
            assertEquals(6,fixture.store.size());assertNull(fixture.failure.get());
        }
    }
    @Test(timeout=30000) public void closingOneGatewayFlowKeepsAnotherActiveConnectionUsable()throws Exception{
        try(Fixture fixture=new Fixture(true);PersistentClient one=new PersistentClient(fixture);PersistentClient two=new PersistentClient(fixture)){
            assertEquals(200,one.exchange().status());assertEquals(200,two.exchange().status());assertEquals(2,fixture.gateway.activeFlows());one.close();
            java.util.concurrent.CompletableFuture<Integer> continuing=java.util.concurrent.CompletableFuture.supplyAsync(()->{try{return two.exchange().status();}catch(Exception error){throw new java.util.concurrent.CompletionException(error);}});
            assertEquals(Integer.valueOf(200),continuing.get(3,TimeUnit.SECONDS));assertNull(fixture.failure.get());
        }
    }
    @Test(timeout=15000) public void overloadConsumesInitialAndLateDatagramsWithoutOriginFallback()throws Exception{
        SessionStore store=new SessionStore();ProxyServer proxy=new ProxyServer(store,new InterceptController(),temporary.newFolder(),socket->true);
        try(java.net.DatagramSocket origin=new java.net.DatagramSocket(new java.net.InetSocketAddress("127.0.0.1",0));Http3Gateway gateway=new Http3Gateway(proxy,socket->true,1)){
            origin.setSoTimeout(250);byte[] initial=InitialSniTest.packet(tech.kwik.core.impl.Version.QUIC_version_1,0,0,InitialSniTest.hello());
            byte[] one=IpPacket.udp(IpPacket.address("10.89.0.2"),IpPacket.address("127.0.0.1"),41000,origin.getLocalPort(),initial),two=IpPacket.udp(IpPacket.address("10.89.0.2"),IpPacket.address("127.0.0.1"),41001,origin.getLocalPort(),initial);java.util.concurrent.atomic.AtomicReference<byte[]> rejected=new java.util.concurrent.atomic.AtomicReference<>();
            assertTrue(gateway.handle(IpPacket.parse(one,one.length),reply->{}));assertEquals(1,gateway.activeFlows());
            assertTrue("Overload must not request TUN passthrough",gateway.handle(IpPacket.parse(two,two.length),rejected::set));assertNotNull(rejected.get());assertEquals(1,rejected.get()[9]);assertEquals(3,rejected.get()[20]);assertEquals(1,gateway.rejectedInitials());
            byte[] late=IpPacket.udp(IpPacket.address("10.89.0.2"),IpPacket.address("127.0.0.1"),41001,origin.getLocalPort(),new byte[]{0x40,1,2,3});assertTrue("Known rejected tuple must not fall through",gateway.handle(IpPacket.parse(late,late.length),reply->fail("Late QUIC data must not be forwarded")));
            try{origin.receive(new DatagramPacket(new byte[1500],1500));fail("Overload sent traffic to origin");}catch(java.net.SocketTimeoutException expected){}
            gateway.close();assertEquals(0,gateway.activeFlows());
        }finally{proxy.stop();store.clear();}
    }
    @Test(timeout=30000) public void staleIdleCallbackCannotCloseANewerAcceptedConnection()throws Exception{
        java.util.concurrent.atomic.AtomicLong idle=new java.util.concurrent.atomic.AtomicLong();
        try(Http3Server server=new Http3Server(origin().serverKeyStore("localhost"),incoming->{HttpCodec.Message response=new HttpCodec.Message();response.startLine="HTTP/1.1 200 OK";response.body=incoming.message.body;response.set("Content-Length",Integer.toString(response.body.length));return response;},idle::set)){
            try(PersistentClient first=new PersistentClient(server.getPort())){assertEquals(200,first.exchange().status());}
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(idle.get()==0&&System.nanoTime()<until)Thread.sleep(10);long old=idle.get();assertTrue("First peer-close callback missing",old>0);
            try(PersistentClient second=new PersistentClient(server.getPort())){assertEquals(200,second.exchange().status());assertFalse("Old callback must not close active new connection",server.closeIfIdle(old));assertEquals(200,second.exchange().status());}
            until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(idle.get()==old&&System.nanoTime()<until)Thread.sleep(10);assertTrue(idle.get()>old);assertFalse(server.closeIfIdle(old));assertTrue(server.closeIfIdle(idle.get()));
        }
    }
    private static final class PersistentClient implements AutoCloseable{
        final tech.kwik.core.QuicClientConnection connection;final Http3Session session;
        PersistentClient(int port)throws Exception{connection=tech.kwik.core.QuicClientConnection.newBuilder().host("localhost").proxy("127.0.0.1").port(port).applicationProtocol("h3").customTrustStore(trust(origin())).maxOpenPeerInitiatedUnidirectionalStreams(3).maxOpenPeerInitiatedBidirectionalStreams(0).connectTimeout(java.time.Duration.ofSeconds(5)).build();session=new Http3Session(connection,false);connection.setPeerInitiatedStreamCallback(session::acceptControl);connection.connect();session.start();}
        PersistentClient(Fixture fixture)throws Exception{connection=tech.kwik.core.QuicClientConnection.newBuilder().host("localhost").port(fixture.port()).applicationProtocol("h3").customTrustStore(trust(fixture.proxy.getAuthority())).maxOpenPeerInitiatedUnidirectionalStreams(3).maxOpenPeerInitiatedBidirectionalStreams(0).connectTimeout(java.time.Duration.ofSeconds(5)).socketFactory(destination->new RedirectSocket(fixture.boundary.getLocalPort(),fixture.port())).build();session=new Http3Session(connection,false);connection.setPeerInitiatedStreamCallback(session::acceptControl);connection.connect();session.start();}
        HttpCodec.Message exchange()throws Exception{tech.kwik.core.QuicStream stream=connection.createStream(true);Http3Codec.writeRequest(stream.getOutputStream(),request(),"localhost");return Http3Codec.readResponse(stream.getInputStream(),"POST");}
        public void close(){connection.close();}
    }
    private static final class Fixture implements Closeable {
        final SessionStore store=new SessionStore();final InterceptController intercept=new InterceptController();
        final ProxyServer proxy;final Http3Server backend;final Http3Gateway gateway;final DatagramSocket boundary;
        final Thread pump;final AtomicReference<Throwable> failure=new AtomicReference<>();volatile boolean active=true;
        Fixture(boolean mitm) throws Exception {this(mitm,false);}
        Fixture(boolean mitm,boolean ipv6) throws Exception {
            backend=new Http3Server(origin().serverKeyStore("localhost"),new DatagramSocket(new InetSocketAddress(ipv6?"::1":"127.0.0.1",0)),request->{
                if(!request.message.startLine.contains("/gateway")&&!request.message.startLine.contains("/edited"))throw new java.io.IOException("Wrong path");
                HttpCodec.Message out=new HttpCodec.Message();out.startLine="HTTP/1.1 200 OK";out.body=request.message.body;out.set("Content-Length",Integer.toString(out.body.length));return out;
            });
            proxy=new ProxyServer(store,intercept,temporary.newFolder(),socket->true);proxy.setMitmEnabled(mitm);proxy.setHttp3Client(new Http3Client(socket->true,trust(origin())));proxy.start(0);
            gateway=new Http3Gateway(proxy,socket->true,2);boundary=new DatagramSocket(new InetSocketAddress("127.0.0.1",0));
            pump=new Thread(()->{
                byte[] buffer=new byte[1500];
                while(active)try {
                    DatagramPacket datagram=new DatagramPacket(buffer,buffer.length);boundary.receive(datagram);
                    byte[] payload=Arrays.copyOf(datagram.getData(),datagram.getLength());InetSocketAddress client=(InetSocketAddress)datagram.getSocketAddress();
                    byte[] raw=IpPacket.udp(InetAddress.getByName(ipv6?"fd00::2":"10.89.0.2").getAddress(),InetAddress.getByName(ipv6?"::1":"127.0.0.1").getAddress(),client.getPort(),backend.getPort(),payload);
                    assertTrue(gateway.handle(IpPacket.parse(raw,raw.length),reply->{
                        IpPacket packet=IpPacket.parse(reply,reply.length);if(packet==null||packet.version!=(ipv6?6:4))throw new java.io.IOException("Invalid reply IP packet family");
                        boundary.send(new DatagramPacket(packet.payload,packet.payload.length,client));
                    }));
                }catch(Exception|AssertionError error){if(active)failure.set(error);}
            },"test-quic-boundary");pump.setDaemon(true);pump.start();
        }
        int port(){return backend.getPort();}
        HttpCodec.Message execute(KeyStore trust,HttpCodec.Message request) throws Exception {
            tech.kwik.core.QuicClientConnection connection=tech.kwik.core.QuicClientConnection.newBuilder().host("localhost").port(backend.getPort())
                    .applicationProtocol("h3").customTrustStore(trust).maxOpenPeerInitiatedUnidirectionalStreams(3)
                    .maxOpenPeerInitiatedBidirectionalStreams(0).connectTimeout(java.time.Duration.ofSeconds(5))
                    .socketFactory(destination->new RedirectSocket(boundary.getLocalPort(),backend.getPort())).build();
            try {
                Http3Session session=new Http3Session(connection,false);connection.setPeerInitiatedStreamCallback(session::acceptControl);
                connection.connect();session.start();tech.kwik.core.QuicStream stream=connection.createStream(true);
                Http3Codec.writeRequest(stream.getOutputStream(),request,"localhost:"+backend.getPort());
                return Http3Codec.readResponse(stream.getInputStream(),request.method());
            }finally{connection.close();}
        }
        void awaitHistory() throws Exception {long limit=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);while(store.size()==0&&System.nanoTime()<limit)Thread.sleep(10);assertEquals(1,store.size());}
        @Override public void close(){active=false;boundary.close();intercept.cancelAll();gateway.close();proxy.stop();backend.close();try{pump.join(1000);}catch(InterruptedException e){Thread.currentThread().interrupt();}}
    }
    /** Simulates the kernel's destination-preserving VPN packet route without configuring host interfaces. */
    private static final class RedirectSocket extends DatagramSocket {
        private final int boundaryPort,originPort;
        RedirectSocket(int boundaryPort,int originPort) throws java.net.SocketException {super(new InetSocketAddress("127.0.0.1",0));this.boundaryPort=boundaryPort;this.originPort=originPort;}
        @Override public void send(DatagramPacket packet) throws java.io.IOException {
            super.send(new DatagramPacket(packet.getData(),packet.getOffset(),packet.getLength(),new InetSocketAddress("127.0.0.1",boundaryPort)));
        }
        @Override public void receive(DatagramPacket packet) throws java.io.IOException {super.receive(packet);packet.setPort(originPort);}
    }
}
