package com.ccs.sprig.benchmark;

import com.ccs.sprig.core.http2.Alpn;
import com.ccs.sprig.core.http2.Http2Connection;
import com.ccs.sprig.core.http3.Http3Server;
import com.ccs.sprig.core.proxy.CertificateAuthority;
import com.ccs.sprig.core.proxy.HttpCodec;
import com.ccs.sprig.core.websocket.WebSocketFrames;
import com.ccs.sprig.core.websocket.WebSocketHandshake;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

/** Explicitly started private-LAN HTTPS/H2/H3/WSS echo endpoint for genuine Android VPN tests. */
public final class ProtocolFixtureMain {
    public static final String HOST="sprig.fixture.test";
    private ProtocolFixtureMain(){}
    public static void main(String[] args)throws Exception{
        String bind="127.0.0.1",token=null;int port=8443,seconds=600;Path ready=null;
        Set<String> seen=new java.util.HashSet<>();
        for(int i=0;i<args.length;i+=2){if(i+1>=args.length||!seen.add(args[i]))throw new IllegalArgumentException("Each option needs one value");String value=args[i+1];switch(args[i]){case"--bind":bind=value;break;case"--port":port=Integer.parseInt(value);break;case"--seconds":seconds=Integer.parseInt(value);break;case"--token":token=value;break;case"--ready-file":ready=Path.of(value);break;default:throw new IllegalArgumentException("Unknown option "+args[i]);}}
        if(!bind.matches("[0-9.]+")||port!=8443||seconds<1||seconds>1800||token==null||!token.matches("[A-Za-z0-9_-]{12,64}"))throw new IllegalArgumentException("Use --bind assigned private IPv4, --port 8443, --seconds 1–1800, --token 12–64 URL-safe characters");
        InetAddress address=InetAddress.getByName(bind);if(!(address.isLoopbackAddress()||address.isSiteLocalAddress())||NetworkInterface.getByInetAddress(address)==null)throw new IllegalArgumentException("Bind must be assigned private IPv4");
        Path temporary=Files.createTempDirectory("sprig-protocol-fixture-");
        try{
            CertificateAuthority authority=new CertificateAuthority(temporary.toFile());
            try(Server server=new Server(address,port,token,authority)){
                Map<String,Object> result=new LinkedHashMap<>();result.put("fixture","sprig-protocol-v1");result.put("host",HOST);result.put("bind",bind);result.put("port",port);result.put("token",token);result.put("originCaDerBase64",Base64.getEncoder().encodeToString(authority.certificateDer()));result.put("expiresAfterSeconds",seconds);
                java.io.StringWriter text=new java.io.StringWriter();Json.write(text,result);if(ready!=null){Files.createDirectories(ready.toAbsolutePath().getParent());Files.writeString(ready,text+"\n");}System.out.println(text);System.out.flush();
                Runtime.getRuntime().addShutdownHook(new Thread(()->{server.close();delete(temporary);},"protocol-fixture-shutdown"));Thread.sleep(seconds*1000L);
            }
        }finally{delete(temporary);}
    }
    private static void delete(Path directory){if(!Files.exists(directory))return;try(java.util.stream.Stream<Path> files=Files.walk(directory)){for(Path path:(Iterable<Path>)files.sorted(java.util.Comparator.reverseOrder())::iterator)Files.deleteIfExists(path);}catch(IOException ignored){/* Test keys remain only in the private temporary directory if the OS refuses cleanup. */}}
    static final class Server implements AutoCloseable{
        final SSLServerSocket tls;final Http3Server h3;final String token;final Set<Socket> sockets=ConcurrentHashMap.newKeySet();
        final ThreadPoolExecutor connections=new ThreadPoolExecutor(2,4,10,TimeUnit.SECONDS,new ArrayBlockingQueue<>(4));
        final ThreadPoolExecutor streams=new ThreadPoolExecutor(2,2,10,TimeUnit.SECONDS,new ArrayBlockingQueue<>(8));final Thread acceptor;
        Server(InetAddress bind,int port,String token,CertificateAuthority ca)throws Exception{
            this.token=token;tls=(SSLServerSocket)ca.serverContext(HOST).getServerSocketFactory().createServerSocket(port,8,bind);
            try{h3=new Http3Server(ca.serverKeyStore(HOST),new DatagramSocket(new InetSocketAddress(bind,tls.getLocalPort())),incoming->reply(incoming.message));}catch(Exception error){tls.close();throw error;}
            acceptor=new Thread(()->{while(!tls.isClosed())try{Socket socket=tls.accept();socket.setSoTimeout(15000);sockets.add(socket);try{connections.execute(()->serve((SSLSocket)socket));}catch(RuntimeException full){sockets.remove(socket);socket.close();}}catch(IOException error){if(!tls.isClosed())close();}},"protocol-fixture-accept");acceptor.setDaemon(true);acceptor.start();
        }
        private HttpCodec.Message reply(HttpCodec.Message request)throws IOException{
            boolean valid=request.startLine.split(" ",3)[1].equals("/sprig-protocol?token="+token);HttpCodec.Message response=new HttpCodec.Message();response.startLine=valid?"HTTP/1.1 200 OK":"HTTP/1.1 404 Not Found";response.body=valid?request.body:new byte[0];response.set("Content-Type","application/octet-stream");response.set("Cache-Control","no-store");HttpCodec.normalizeLength(response,false);return response;
        }
        private void serve(SSLSocket socket){
            try(SSLSocket owned=socket){SSLParameters parameters=owned.getSSLParameters();Alpn.configure(parameters,"h2","http/1.1");owned.setSSLParameters(parameters);owned.startHandshake();BufferedInputStream input=new BufferedInputStream(owned.getInputStream());
                if("h2".equals(Alpn.selected(owned)))Http2Connection.serve(input,owned.getOutputStream(),owned,streams,(request,authority,scheme)->reply(request));
                else{HttpCodec.Message request=HttpCodec.readRequest(input,null);if(request==null)return;if(WebSocketHandshake.isWebSocket(request)){
                    if(!request.startLine.split(" ",3)[1].equals("/sprig-protocol?token="+token))throw new IOException("Fixture token mismatch");WebSocketHandshake.validateRequest(request);HttpCodec.Message upgrade=new HttpCodec.Message();upgrade.startLine="HTTP/1.1 101 Switching Protocols";upgrade.set("Upgrade","websocket");upgrade.set("Connection","Upgrade");upgrade.set("Sec-WebSocket-Accept",WebSocketHandshake.accept(request.header("Sec-WebSocket-Key")));upgrade.writeTo(owned.getOutputStream());
                    int count=0;for(WebSocketFrames.Frame frame;(frame=WebSocketFrames.read(input,true))!=null&&count++<12;){WebSocketFrames.write(owned.getOutputStream(),false,frame.fin,frame.opcode==9?10:frame.opcode,frame.payload,new SecureRandom());if(frame.opcode==8)break;}
                }else reply(request).writeTo(owned.getOutputStream());}
            }catch(IOException|RuntimeException expected){/* The peer verifies exact bytes/status and records failures. */}finally{sockets.remove(socket);}
        }
        public void close(){try{tls.close();}catch(IOException ignored){}h3.close();for(Socket socket:sockets)try{socket.close();}catch(IOException ignored){}connections.shutdownNow();streams.shutdownNow();}
    }
}
