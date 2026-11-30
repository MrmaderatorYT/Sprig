package com.ccs.sprig.core.proxy;

import com.ccs.sprig.core.InterceptController;
import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.model.SessionStore;
import com.ccs.sprig.core.net.CallCancellation;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import javax.net.ssl.SSLSocketFactory;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ConnectCollisionTest {
    @Rule public TemporaryFolder temporary=new TemporaryFolder();
    private ProxyServer proxy(Supplier<Socket> sockets,AtomicInteger protectedCount,SSLSocketFactory tls)throws IOException{
        return new ProxyServer(new SessionStore(),new InterceptController(),temporary.newFolder(),socket->{assertTrue(socket.isBound());assertFalse(socket.isConnected());protectedCount.incrementAndGet();return true;},tls,sockets);
    }
    private byte[] post(){return "POST / HTTP/1.1\r\nHost: fixture.invalid\r\nContent-Length: 3\r\n\r\nabc".getBytes(StandardCharsets.US_ASCII);}
    @Test(timeout=10000) public void twoPreConnectCollisionsThenPostIsWrittenExactlyOnce()throws Exception{
        AtomicInteger created=new AtomicInteger(),protectedCount=new AtomicInteger();List<Socket> failed=new ArrayList<>();
        try(ServerSocket server=new ServerSocket(0,4,InetAddress.getLoopbackAddress())){
            CompletableFuture<HttpCodec.Message> received=new CompletableFuture<>();AtomicInteger accepted=new AtomicInteger();Thread peer=new Thread(()->{try(Socket socket=server.accept()){accepted.incrementAndGet();HttpCodec.Message message=HttpCodec.readRequest(new BufferedInputStream(socket.getInputStream()),null);received.complete(message);socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK".getBytes(StandardCharsets.US_ASCII));}catch(Exception error){received.completeExceptionally(error);}});peer.setDaemon(true);peer.start();
            ProxyServer proxy=proxy(()->{if(created.incrementAndGet()<=2){Socket socket=collision();failed.add(socket);return socket;}return new Socket();},protectedCount,(SSLSocketFactory)SSLSocketFactory.getDefault());
            try{Exchange result=proxy.replay("http://127.0.0.1:"+server.getLocalPort()+"/",post(),"HTTP/1.1");assertEquals(200,result.status);HttpCodec.Message request=received.get(2,TimeUnit.SECONDS);assertEquals("POST",request.method());assertArrayEquals("abc".getBytes(StandardCharsets.US_ASCII),request.body);assertEquals(3,created.get());assertEquals(3,protectedCount.get());assertEquals(1,accepted.get());for(Socket socket:failed)assertTrue(socket.isClosed());}finally{proxy.stop();}peer.join(1000);
        }
    }
    @Test public void threeCollisionsExhaustTheBoundAndCloseEverySocket()throws Exception{
        AtomicInteger created=new AtomicInteger(),protect=new AtomicInteger();List<Socket> sockets=new ArrayList<>();ProxyServer proxy=proxy(()->{created.incrementAndGet();Socket socket=collision();sockets.add(socket);return socket;},protect,(SSLSocketFactory)SSLSocketFactory.getDefault());
        try{try{proxy.replay("http://127.0.0.1:9/",post(),"HTTP/1.1");fail();}catch(BindException expected){}assertEquals(3,created.get());assertEquals(3,protect.get());for(Socket socket:sockets)assertTrue(socket.isClosed());}finally{proxy.stop();}
    }
    @Test public void cancellationDuringCollisionNeverCreatesAnotherSocket()throws Exception{
        AtomicInteger created=new AtomicInteger(),protect=new AtomicInteger();CallCancellation.Token token=new CallCancellation.Token();ProxyServer proxy=proxy(()->{created.incrementAndGet();return new Socket(){@Override public void connect(SocketAddress address,int timeout)throws IOException{token.cancel();throw new BindException("fixture collision");}};},protect,(SSLSocketFactory)SSLSocketFactory.getDefault());
        try(CallCancellation.Scope scope=CallCancellation.enter(token)){try{proxy.replay("http://127.0.0.1:9/",post(),"HTTP/1.1");fail();}catch(InterruptedIOException expected){}assertEquals(1,created.get());assertEquals(1,protect.get());}finally{proxy.stop();}
    }
    @Test public void unrelatedSocketFailureIsNotRetried()throws Exception{
        AtomicInteger created=new AtomicInteger(),protect=new AtomicInteger();ProxyServer proxy=proxy(()->{created.incrementAndGet();return new Socket(){@Override public void connect(SocketAddress address,int timeout)throws IOException{throw new SocketException("Invalid argument");}};},protect,(SSLSocketFactory)SSLSocketFactory.getDefault());
        try{try{proxy.replay("http://127.0.0.1:9/",post(),"HTTP/1.1");fail();}catch(SocketException expected){assertEquals("Invalid argument",expected.getMessage());}assertEquals(1,created.get());}finally{proxy.stop();}
    }
    @Test(timeout=10000) public void tlsBindExceptionIsOutsideTheRetryBoundary()throws Exception{
        AtomicInteger created=new AtomicInteger(),protect=new AtomicInteger();try(ServerSocket server=new ServerSocket(0,4,InetAddress.getLoopbackAddress())){
            CompletableFuture<Socket> accepted=new CompletableFuture<>();Thread peer=new Thread(()->{try{accepted.complete(server.accept());}catch(IOException e){accepted.completeExceptionally(e);}});peer.setDaemon(true);peer.start();
            ProxyServer proxy=proxy(()->{created.incrementAndGet();return new Socket();},protect,new FailingTls());
            try{try{proxy.replay("https://127.0.0.1:"+server.getLocalPort()+"/",post(),"HTTP/1.1");fail();}catch(BindException expected){assertEquals("TLS fixture failure",expected.getMessage());}assertEquals(1,created.get());accepted.get(2,TimeUnit.SECONDS).close();}finally{proxy.stop();}peer.join(1000);
        }
    }
    private static Socket collision(){return new Socket(){@Override public void connect(SocketAddress address,int timeout)throws IOException{throw new BindException("fixture collision");}};}
    private static final class FailingTls extends SSLSocketFactory {
        @Override public String[] getDefaultCipherSuites(){return new String[0];}@Override public String[] getSupportedCipherSuites(){return new String[0];}
        @Override public Socket createSocket(Socket socket,String host,int port,boolean autoClose)throws IOException{throw new BindException("TLS fixture failure");}
        @Override public Socket createSocket(String host,int port)throws IOException{throw new IOException("Unused fixture method");}@Override public Socket createSocket(String host,int port,InetAddress local,int localPort)throws IOException{throw new IOException("Unused fixture method");}@Override public Socket createSocket(InetAddress host,int port)throws IOException{throw new IOException("Unused fixture method");}@Override public Socket createSocket(InetAddress host,int port,InetAddress local,int localPort)throws IOException{throw new IOException("Unused fixture method");}
    }
}
