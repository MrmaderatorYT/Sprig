package com.ccs.sprig.core.proxy;

import com.ccs.sprig.core.InterceptController;
import com.ccs.sprig.core.model.SessionStore;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** A page asks for many resources at once: they wait for admission and reuse only their own client's origin connection. */
public class BrowserTrafficTest {
    @Rule public TemporaryFolder directory=new TemporaryFolder();
    private final InterceptController intercept=new InterceptController();
    private ProxyServer proxy;private Origin origin;
    @Before public void prepare()throws Exception {
        proxy=new ProxyServer(new SessionStore(),intercept,directory.newFolder("ca"),socket->socket.isBound());origin=new Origin();
    }
    @After public void close()throws Exception {proxy.stop();origin.close();}

    @Test(timeout=30000) public void burstAboveTheOriginBudgetWaitsInsteadOfFailing()throws Exception {
        proxy.setConnectionLimit(2);proxy.start(0);origin.delayMillis=20;
        ExecutorService clients=Executors.newFixedThreadPool(32);
        try {
            List<Future<Integer>> results=new ArrayList<>();
            for(int i=0;i<32;i++)results.add(clients.submit(()->{try(Client client=new Client()){return client.send("GET","/burst","").status();}}));
            for(Future<Integer> result:results)assertEquals(200,(int)result.get(20,TimeUnit.SECONDS));
            assertEquals(32,origin.requests.get());assertTrue("budget exceeded: "+origin.peak.get(),origin.peak.get()<=2);
        }finally{clients.shutdownNow();}
    }
    @Test(timeout=30000) public void idleKeepAliveClientsGiveWayToWaitingOnes()throws Exception {
        proxy.start(0);List<Client> idle=new ArrayList<>();
        try {
            for(int i=0;i<32;i++){Client client=new Client();idle.add(client);assertEquals(200,client.send("GET","/idle","").status());}
            long started=System.nanoTime();
            try(Client late=new Client()){assertEquals(200,late.send("GET","/late","").status());}
            assertTrue("Must not wait for the idle timeout",System.nanoTime()-started<TimeUnit.SECONDS.toNanos(3));
        }finally{for(Client client:idle)client.close();}
    }
    @Test(timeout=30000) public void waitingClientIsServedAsSoonAsAnotherBecomesIdle()throws Exception {
        proxy.start(0);origin.delayMillis=100;List<Client> open=new ArrayList<>();ExecutorService clients=Executors.newFixedThreadPool(33);
        try {
            for(int i=0;i<33;i++)open.add(new Client()); // The last one finds every worker taken and nobody idle yet.
            long started=System.nanoTime();List<Future<Integer>> results=new ArrayList<>();
            for(Client client:open)results.add(clients.submit(()->client.send("GET","/busy","").status()));
            for(Future<Integer> result:results)assertEquals(200,(int)result.get(20,TimeUnit.SECONDS));
            assertTrue("Must not wait for the idle timeout",System.nanoTime()-started<TimeUnit.SECONDS.toNanos(4));
        }finally{for(Client client:open)client.close();clients.shutdownNow();}
    }
    /** A browser repeats a request whose reused connection closed without a response, so the origin must not have seen it. */
    @Test(timeout=40000) public void connectionClosedToMakeRoomNeverSwallowsAnAcceptedRequest()throws Exception {
        proxy.start(0);ExecutorService clients=Executors.newFixedThreadPool(40);
        java.util.Set<String> unanswered=ConcurrentHashMap.newKeySet();AtomicInteger answered=new AtomicInteger();
        long end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(1500);List<Future<?>> running=new ArrayList<>();
        try {
            for(int t=0;t<40;t++) {
                int id=t;
                running.add(clients.submit(()->{
                    java.util.Random random=new java.util.Random(id);
                    for(int n=0;System.nanoTime()<end;n++)try(Client client=new Client()) {
                        client.send("GET","/warm","");Thread.sleep(random.nextInt(3));String path="/change-"+id+"-"+n;
                        try{if(client.send("POST",path,"x=1")==null)unanswered.add(path);else answered.incrementAndGet();}catch(IOException closed){unanswered.add(path);}
                    }catch(IOException closedBeforeTheChange){ }
                    return null;
                }));
            }
            for(Future<?> client:running)client.get(20,TimeUnit.SECONDS);
        }finally{clients.shutdownNow();}
        assertTrue(answered.get()>0);
        unanswered.retainAll(origin.changes);
        assertEquals("Reached the origin but the client saw a closed connection",java.util.Set.of(),unanswered);
    }
    @Test(timeout=20000) public void originConnectionIsReusedOnlyWithinOneClientConnection()throws Exception {
        proxy.start(0);
        try(Client first=new Client();Client second=new Client()) {
            for(int i=0;i<4;i++)assertEquals(200,first.send("GET","/a"+i,"").status());
            assertEquals(1,origin.connections.get());
            assertEquals(200,second.send("GET","/b","").status());
            assertEquals("Another client must not inherit the connection",2,origin.connections.get());
        }
        for(int i=0;i<200&&!origin.open.isEmpty();i++)Thread.sleep(10);
        assertTrue("Origin connections must end with their client",origin.open.isEmpty());
    }
    @Test(timeout=20000) public void staleOriginConnectionIsReplacedForASafeRequest()throws Exception {
        proxy.start(0);origin.closeAfterResponse=true;
        try(Client client=new Client()) {
            assertEquals(200,client.send("GET","/one","").status());
            for(int i=0;i<200&&!origin.open.isEmpty();i++)Thread.sleep(10);
            assertEquals(200,client.send("GET","/two","").status());
            assertEquals(2,origin.connections.get());assertEquals(2,origin.requests.get());
        }
    }
    @Test(timeout=20000) public void stateChangingRequestIsNeverSentTwice()throws Exception {
        proxy.start(0);
        try(Client client=new Client()) {
            assertEquals(200,client.send("GET","/one","").status());
            origin.dropWithoutResponse=true;
            assertEquals(502,client.send("POST","/change","x=1").status());
            assertEquals("POST uses a new connection and is not repeated",2,origin.requests.get());
        }
    }
    @Test(timeout=20000) public void freshConnectionFailureIsNotRetried()throws Exception {
        proxy.start(0);origin.dropWithoutResponse=true;
        try(Client client=new Client()) {assertEquals(502,client.send("GET","/one","").status());assertEquals(1,origin.requests.get());}
    }

    @Test(timeout=30000) public void burstAboveTheInterceptQueueWaitsForItsTurn()throws Exception {
        proxy.start(0);intercept.setEnabled(true);ExecutorService clients=Executors.newFixedThreadPool(24);
        try {
            List<Future<Integer>> results=new ArrayList<>();
            for(int i=0;i<24;i++)results.add(clients.submit(()->{try(Client client=new Client()){return client.send("GET","/held","").status();}}));
            for(int i=0;i<500&&intercept.pending().size()<InterceptController.MAX_PENDING;i++)Thread.sleep(10);
            assertEquals(InterceptController.MAX_PENDING,intercept.pending().size());assertEquals(0,origin.requests.get());
            for(int i=0;i<1000&&origin.requests.get()<24;i++) {
                for(InterceptController.Pending pending:intercept.pending())intercept.forward(pending.id,pending.rawRequest);
                Thread.sleep(10);
            }
            for(Future<Integer> result:results)assertEquals(200,(int)result.get(10,TimeUnit.SECONDS));
        }finally{intercept.setEnabled(false);clients.shutdownNow();}
    }
    @Test(timeout=30000) public void requestBodiesShareOneBoundAndReturnIt()throws Exception {
        proxy.setConnectionLimit(1);proxy.start(0);
        String large="x".repeat(HttpCodec.MAX_BODY);
        try(Client holder=new Client();Client waiting=new Client()) {
            // Announces a full-size body and sends only part of it: the whole bound is taken before the body is read.
            holder.begin(large.length());holder.socket.getOutputStream().write(large.substring(0,1000).getBytes(StandardCharsets.US_ASCII));Thread.sleep(200);
            waiting.begin(2);waiting.socket.getOutputStream().write("ok".getBytes(StandardCharsets.US_ASCII));Thread.sleep(300);
            assertEquals("Must wait for the shared bound",0,origin.requests.get());
            holder.close();
            assertEquals(200,HttpCodec.readResponse(waiting.input,"POST").status());
        }
        // Twice the bound in sequence proves that every exchange returns its bytes.
        try(Client client=new Client()){for(int i=0;i<2;i++)assertEquals(200,client.send("POST","/large",large).status());}
    }

    private final class Client implements AutoCloseable {
        final Socket socket=new Socket("127.0.0.1",proxy.getPort());final InputStream input;
        Client()throws IOException {socket.setSoTimeout(15000);input=new BufferedInputStream(socket.getInputStream());}
        HttpCodec.Message send(String method,String path,String body)throws IOException {
            String length=body.isEmpty()?"":"Content-Length: "+body.length()+"\r\n";
            socket.getOutputStream().write((method+" http://127.0.0.1:"+origin.server.getLocalPort()+path+" HTTP/1.1\r\nHost: 127.0.0.1:"+origin.server.getLocalPort()+"\r\n"+length+"\r\n"+body).getBytes(StandardCharsets.US_ASCII));
            return HttpCodec.readResponse(input,method);
        }
        void begin(int length)throws IOException {
            socket.getOutputStream().write(("POST http://127.0.0.1:"+origin.server.getLocalPort()+"/upload HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: "+length+"\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        }
        @Override public void close()throws IOException {socket.close();}
    }
    private static final class Origin implements AutoCloseable {
        final ServerSocket server=new ServerSocket(0,64,InetAddress.getByName("127.0.0.1"));final ExecutorService work=Executors.newFixedThreadPool(48);
        final AtomicInteger connections=new AtomicInteger(),requests=new AtomicInteger(),active=new AtomicInteger(),peak=new AtomicInteger();
        final java.util.Set<Socket> open=ConcurrentHashMap.newKeySet();final java.util.Set<String> changes=ConcurrentHashMap.newKeySet();
        volatile int delayMillis;volatile boolean closeAfterResponse,dropWithoutResponse;
        Origin()throws IOException {work.execute(()->{while(!server.isClosed())try{Socket socket=server.accept();connections.incrementAndGet();open.add(socket);work.execute(()->serve(socket));}catch(IOException ended){return;}});}
        void serve(Socket socket) {
            try(socket) {
                InputStream input=new BufferedInputStream(socket.getInputStream());
                for(;;) {
                    HttpCodec.Message request=HttpCodec.readRequest(input,socket.getOutputStream());if(request==null)return;
                    if("POST".equals(request.method()))changes.add(request.startLine.split(" ")[1]);
                    requests.incrementAndGet();peak.accumulateAndGet(active.incrementAndGet(),Math::max);
                    try{Thread.sleep(delayMillis);}finally{active.decrementAndGet();}
                    if(dropWithoutResponse)return;
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".getBytes(StandardCharsets.US_ASCII));
                    if(closeAfterResponse)return;
                }
            }catch(IOException|InterruptedException ended){}finally{open.remove(socket);}
        }
        @Override public void close()throws IOException {server.close();for(Socket socket:open)socket.close();work.shutdownNow();}
    }
}
