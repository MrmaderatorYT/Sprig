package com.ccs.sprig.benchmark;

import com.ccs.sprig.core.http2.Alpn;
import com.ccs.sprig.core.http2.Http2Connection;
import com.ccs.sprig.core.http3.Http3Client;
import com.ccs.sprig.core.proxy.CertificateAuthority;
import com.ccs.sprig.core.proxy.HttpCodec;
import com.ccs.sprig.core.websocket.WebSocketFrames;
import com.ccs.sprig.core.websocket.WebSocketHandshake;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.util.Collections;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.TrustManagerFactory;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class ProtocolFixtureTest {
    @Rule public TemporaryFolder temporary=new TemporaryFolder();
    @Test(timeout=30000) public void privateProtocolFixtureEchoesRealTlsH2H3AndWebsocketWithToken()throws Exception{
        CertificateAuthority ca=new CertificateAuthority(temporary.newFolder());KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());trust.load(null);trust.setCertificateEntry("test",CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(ca.certificateDer())));TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);SSLContext context=SSLContext.getInstance("TLS");context.init(null,managers.getTrustManagers(),null);
        try(ProtocolFixtureMain.Server server=new ProtocolFixtureMain.Server(InetAddress.getByName("127.0.0.1"),0,"fixtureProtocolToken",ca)){
            int port=server.tls.getLocalPort();String path="/sprig-protocol?token=fixtureProtocolToken";
            for(String protocol:new String[]{"http/1.1","h2"})try(SSLSocket socket=connect(context,port,protocol)){
                BufferedInputStream input=new BufferedInputStream(socket.getInputStream());HttpCodec.Message message=request(path);HttpCodec.Message response;
                if(protocol.equals("h2")){assertEquals("h2",Alpn.selected(socket));response=Http2Connection.exchange(input,socket.getOutputStream(),socket,message,ProtocolFixtureMain.HOST+":"+port,"https");}
                else{message.writeTo(socket.getOutputStream());response=HttpCodec.readResponse(input,"POST");}
                assertEquals(200,response.status());assertArrayEquals(message.body,response.body);
            }
            try(Http3Client h3=new Http3Client(socket->true,trust)){HttpCodec.Message request=request(path),response=h3.execute(ProtocolFixtureMain.HOST,"127.0.0.1",port,request);assertEquals(200,response.status());assertArrayEquals(request.body,response.body);}
            try(SSLSocket socket=connect(context,port,"http/1.1")){
                HttpCodec.Message ws=WebSocketHandshake.clientRequest(java.net.URI.create("wss://"+ProtocolFixtureMain.HOST+":"+port+path),"",new SecureRandom());ws.writeTo(socket.getOutputStream());BufferedInputStream input=new BufferedInputStream(socket.getInputStream());WebSocketHandshake.validateResponse(ws,HttpCodec.readWebSocketResponse(input));byte[] message={0,1,13,10,(byte)255};WebSocketFrames.write(socket.getOutputStream(),true,true,2,message,new SecureRandom());assertArrayEquals(message,WebSocketFrames.read(input,false).payload);WebSocketFrames.write(socket.getOutputStream(),true,true,8,new byte[]{3,(byte)232},new SecureRandom());assertEquals(8,WebSocketFrames.read(input,false).opcode);
            }
            try(SSLSocket socket=connect(context,port,"http/1.1")){request("/sprig-protocol?token=wrong").writeTo(socket.getOutputStream());assertEquals(404,HttpCodec.readResponse(socket.getInputStream(),"POST").status());}
        }
    }
    private static SSLSocket connect(SSLContext context,int port,String alpn)throws Exception{Socket plain=new Socket();plain.connect(new InetSocketAddress("127.0.0.1",port),3000);SSLSocket socket=(SSLSocket)context.getSocketFactory().createSocket(plain,ProtocolFixtureMain.HOST,port,true);socket.setSoTimeout(5000);SSLParameters parameters=socket.getSSLParameters();parameters.setEndpointIdentificationAlgorithm("HTTPS");parameters.setServerNames(Collections.singletonList(new SNIHostName(ProtocolFixtureMain.HOST)));Alpn.configure(parameters,alpn);socket.setSSLParameters(parameters);socket.startHandshake();return socket;}
    private static HttpCodec.Message request(String path){HttpCodec.Message message=new HttpCodec.Message();message.startLine="POST "+path+" HTTP/1.1";message.set("Host",ProtocolFixtureMain.HOST);message.body=new byte[16384];for(int i=0;i<message.body.length;i++)message.body[i]=(byte)(i*17);HttpCodec.normalizeLength(message,false);return message;}
}
