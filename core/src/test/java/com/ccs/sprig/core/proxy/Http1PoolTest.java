package com.ccs.sprig.core.proxy;

import com.ccs.sprig.core.InterceptController;
import com.ccs.sprig.core.model.SessionStore;
import com.ccs.sprig.core.net.CallCancellation;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class Http1PoolTest {
    @Rule public TemporaryFolder temp=new TemporaryFolder();
    private ProxyServer proxy(){try{return new ProxyServer(new SessionStore(),new InterceptController(),temp.newFolder(),socket->true);}catch(IOException e){throw new RuntimeException(e);}}
    private byte[] request(String path,String extra){return ("GET "+path+" HTTP/1.1\r\nHost: fixture.invalid\r\n"+extra+"\r\n").getBytes(StandardCharsets.ISO_8859_1);}
    @Test(timeout=10000) public void onlyExactCredentialFreeForcedHttp1RequestsReuse()throws Exception{
        try(Fixture fixture=new Fixture(false,false)){
            ProxyServer proxy=proxy();try{
                String url=fixture.url();byte[] same=request("/same","");
                assertEquals("1",body(proxy.replay(url,same,"HTTP/1.1")));assertEquals("1",body(proxy.replay(url,same,"HTTP/1.1")));assertEquals(1,fixture.accepted.get());
                assertEquals("2",body(proxy.replay(url,request("/same","Cookie: private=value\r\n"),"HTTP/1.1")));assertEquals("1",body(proxy.replay(url,same,"HTTP/1.1")));assertEquals(2,fixture.accepted.get());
                assertEquals("3",body(proxy.replay(url,request("/same","X-Test: other\r\n"),"HTTP/1.1")));assertEquals("4",body(proxy.replay(url,same,"HTTP/1.1",true)));assertEquals(4,fixture.accepted.get());
            }finally{proxy.stop();}
        }
    }
    @Test(timeout=10000) public void closeResponsesAreNeverReusedAndStaleConnectionsAreNotRetried()throws Exception{
        try(Fixture fixture=new Fixture(true,false)){ProxyServer proxy=proxy();try{proxy.replay(fixture.url(),request("/", ""),"HTTP/1.1");proxy.replay(fixture.url(),request("/", ""),"HTTP/1.1");assertEquals(2,fixture.accepted.get());}finally{proxy.stop();}}
        try(Fixture fixture=new Fixture(false,true)){ProxyServer proxy=proxy();try{proxy.replay(fixture.url(),request("/", ""),"HTTP/1.1");assertTrue(fixture.closed.await(1,TimeUnit.SECONDS));try{proxy.replay(fixture.url(),request("/", ""),"HTTP/1.1");fail("Stale socket must fail without retry");}catch(IOException expected){}assertEquals(1,fixture.accepted.get());}finally{proxy.stop();}}
    }
    @Test(timeout=10000) public void normalizedEofDelimitedResponseNeverReturnsToIdle()throws Exception{
        try(Fixture fixture=new Fixture(false,false,true)){ProxyServer proxy=proxy();try{assertEquals("1",body(proxy.replay(fixture.url(),request("/", ""),"HTTP/1.1")));assertEquals("2",body(proxy.replay(fixture.url(),request("/", ""),"HTTP/1.1")));assertEquals(2,fixture.accepted.get());}finally{proxy.stop();}}
    }
    @Test(timeout=10000) public void expiredCallTokenCannotCloseANewBorrower()throws Exception{
        try(Fixture fixture=new Fixture(false,false)){ProxyServer proxy=proxy();try{
            CallCancellation.Token previous=new CallCancellation.Token();try(CallCancellation.Scope scope=CallCancellation.enter(previous)){proxy.replay(fixture.url(),request("/", ""),"HTTP/1.1");}
            assertTrue(previous.isCancelled());assertEquals("1",body(proxy.replay(fixture.url(),request("/", ""),"HTTP/1.1")));assertEquals(1,fixture.accepted.get());
        }finally{proxy.stop();}}
    }
    @Test public void leaseDetachProtectsReturnedSocketFromLateCancellationAndStopClosesIdle()throws Exception{
        AtomicInteger closed=new AtomicInteger();Http1Pool pool=new Http1Pool(socket->{closed.incrementAndGet();try{socket.close();}catch(IOException ignored){}});
        Socket socket=new Socket();Http1Pool.Lease first=pool.borrow("same");first.socket(socket);first.input(new BufferedInputStream(new ByteArrayInputStream(new byte[0])));first.release(true);
        Http1Pool.Lease second=pool.borrow("same");assertSame(socket,second.socket());first.close();assertEquals(0,closed.get());assertFalse(socket.isClosed());second.release(true);pool.stop();assertEquals(1,closed.get());assertTrue(socket.isClosed());
    }
    @Test public void idleCountIsBoundedAndCancelledLeaseNeverReturnsToPool()throws Exception{
        AtomicInteger closed=new AtomicInteger();Http1Pool pool=new Http1Pool(socket->{closed.incrementAndGet();try{socket.close();}catch(IOException ignored){}});
        for(int i=0;i<6;i++){Http1Pool.Lease lease=pool.borrow("k"+i);lease.socket(new Socket());lease.input(new BufferedInputStream(new ByteArrayInputStream(new byte[0])));lease.release(true);}assertEquals(2,closed.get());pool.stop();assertEquals(6,closed.get());
        Http1Pool.Lease cancelled=pool.borrow("cancel");cancelled.socket(new Socket());cancelled.close();cancelled.release(true);assertEquals(7,closed.get());
    }
    @Test public void expiredIdleSocketIsClosedBeforeBorrow(){
        java.util.concurrent.atomic.AtomicLong clock=new java.util.concurrent.atomic.AtomicLong();AtomicInteger closed=new AtomicInteger();Http1Pool pool=new Http1Pool(socket->{closed.incrementAndGet();try{socket.close();}catch(IOException ignored){}},clock::get);
        Http1Pool.Lease first=pool.borrow("key");try{first.socket(new Socket());first.input(new BufferedInputStream(new ByteArrayInputStream(new byte[0])));}catch(IOException error){throw new AssertionError(error);}first.release(true);clock.set(Http1Pool.IDLE_NANOS);Http1Pool.Lease next=pool.borrow("key");assertNull(next.socket());assertEquals(1,closed.get());next.close();pool.stop();
    }
    private String body(com.ccs.sprig.core.model.Exchange e){return new String(e.responseBody,StandardCharsets.US_ASCII);}
    private static final class Fixture implements AutoCloseable {
        final ServerSocket server=new ServerSocket(0,8,InetAddress.getLoopbackAddress());final AtomicInteger accepted=new AtomicInteger();final CountDownLatch closed=new CountDownLatch(1);
        final Set<Socket> sockets=Collections.newSetFromMap(new ConcurrentHashMap<Socket,Boolean>());
        final ExecutorService workers=new ThreadPoolExecutor(4,4,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(8),r->{Thread t=new Thread(r);t.setDaemon(true);return t;});final Thread accept;
        Fixture(boolean closeHeader,boolean stale)throws IOException{this(closeHeader,stale,false);}
        Fixture(boolean closeHeader,boolean stale,boolean eof)throws IOException{accept=new Thread(()->{while(!server.isClosed())try{Socket socket=server.accept();sockets.add(socket);int number=accepted.incrementAndGet();workers.execute(()->{try(Socket connection=socket){connection.setSoTimeout(2000);InputStream in=new BufferedInputStream(connection.getInputStream());while(true){HttpCodec.Message req=HttpCodec.readRequest(in,null);if(req==null)return;byte[] body=(""+number).getBytes(StandardCharsets.US_ASCII);String header="HTTP/1.1 200 OK\r\n"+(eof?"":"Content-Length: "+body.length+"\r\n")+"Connection: "+(closeHeader?"close":"keep-alive")+"\r\n\r\n";connection.getOutputStream().write(header.getBytes(StandardCharsets.US_ASCII));connection.getOutputStream().write(body);connection.getOutputStream().flush();if(closeHeader||stale||eof)return;}}catch(IOException ignored){}finally{sockets.remove(socket);closed.countDown();}});}catch(IOException|RejectedExecutionException ignored){}});accept.setDaemon(true);accept.start();}
        String url(){return "http://127.0.0.1:"+server.getLocalPort()+"/same";}
        @Override public void close()throws Exception{server.close();for(Socket socket:sockets)socket.close();workers.shutdownNow();accept.join(1000);}
    }
}
