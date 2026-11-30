package com.ccs.sprig.fixture;

import android.app.Activity;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.util.Base64;
import android.widget.TextView;
import com.ccs.sprig.core.http2.Alpn;
import com.ccs.sprig.core.http2.Http2Connection;
import com.ccs.sprig.core.http3.Http3Client;
import com.ccs.sprig.core.proxy.HttpCodec;
import com.ccs.sprig.core.websocket.WebSocketFrames;
import com.ccs.sprig.core.websocket.WebSocketHandshake;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.TrustManagerFactory;
import org.json.JSONArray;
import org.json.JSONObject;

/** Separate UID, explicit local target and CA. Sockets are intentionally NOT protected from Sprig VPN. */
public final class ProtocolFixtureActivity extends Activity {
    private static final String HOST="sprig.fixture.test";
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(1));
    private final Set<Socket> sockets=Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final AtomicBoolean done=new AtomicBoolean();private volatile Http3Client quic;private volatile boolean cancelled;private TextView status;
    @Override public void onCreate(Bundle state){super.onCreate(state);status=new TextView(this);status.setPadding(24,100,24,24);status.setTextSize(18);setContentView(status);
        if(state!=null){cancelled=true;worker.shutdownNow();status.setText("Fixture recreation: traffic is not repeated.");return;}
        status.setText("Testing HTTPS / H2 / H3 / WSS through selected VPN…");worker.execute(this::run);
    }
    private void run(){JSONObject report=new JSONObject();JSONArray checks=new JSONArray();String runId=getIntent().getStringExtra("run_id");
        try{
            String ip=getIntent().getStringExtra("ip"),token=getIntent().getStringExtra("token"),certificate=getIntent().getStringExtra("ca");
            require(ip!=null&&ip.matches("(?:10\\.[0-9.]+|192\\.168\\.[0-9.]+|172\\.(?:1[6-9]|2[0-9]|3[01])\\.[0-9.]+)"),"Explicit private IPv4 required");byte[] octets=InetAddress.getByName(ip).getAddress();require(octets.length==4,"IPv4 required");
            require(token!=null&&token.matches("[A-Za-z0-9_-]{12,64}"),"Explicit fixture token required");require(certificate!=null&&certificate.length()<8192,"Explicit bounded fixture CA required");require(runId!=null&&runId.matches("[a-f0-9]{32}"),"Explicit run ID required");
            KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());trust.load(null);trust.setCertificateEntry("sprig-fixture",CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(Base64.decode(certificate,Base64.DEFAULT))));TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);SSLContext context=SSLContext.getInstance("TLS");context.init(null,managers.getTrustManagers(),null);
            ConnectivityManager connectivity=getSystemService(ConnectivityManager.class);long readyStarted=android.os.SystemClock.elapsedRealtime();boolean vpn=false;
            do{NetworkCapabilities network=connectivity.getNetworkCapabilities(connectivity.getActiveNetwork());vpn=network!=null&&network.hasTransport(NetworkCapabilities.TRANSPORT_VPN);if(vpn||cancelled)break;android.os.SystemClock.sleep(50);}while(android.os.SystemClock.elapsedRealtime()-readyStarted<5000);
            report.put("vpnReadyWaitMillis",android.os.SystemClock.elapsedRealtime()-readyStarted);report.put("vpnTransportAtStart",vpn);require(vpn&&!cancelled,"Fixture requires the selected VPN active within 5s");
            int rounds=getIntent().getIntExtra("rounds",1);require(rounds>=1&&rounds<=10,"Use 1–10 rounds");report.put("rounds",rounds);report.put("before",metrics());String path="/sprig-protocol?token="+token;int passed=0;
            for(int round=0;round<rounds;round++)for(String protocol:new String[]{"HTTP/1.1","HTTP/2","HTTP/3","WSS"}){if(cancelled)throw new java.io.IOException("Fixture cancelled");JSONObject check=new JSONObject();check.put("protocol",protocol);check.put("round",round+1);long started=android.os.SystemClock.elapsedRealtime();try{
                if(protocol.equals("HTTP/3")){quic=new Http3Client(socket->true,trust);try{verify(quic.execute(HOST,ip,8443,request(path)));}finally{quic.close();quic=null;}}
                else try(SSLSocket tls=connect(context,ip,protocol.equals("HTTP/2")?"h2":"http/1.1")){
                    BufferedInputStream input=new BufferedInputStream(tls.getInputStream());if(protocol.equals("HTTP/2")){require("h2".equals(Alpn.selected(tls)),"ALPN h2 was not selected");verify(Http2Connection.exchange(input,tls.getOutputStream(),tls,request(path),HOST+":8443","https"));}
                    else if(protocol.equals("WSS"))websocket(tls,input,path);
                    else{request(path).writeTo(tls.getOutputStream());verify(HttpCodec.readResponse(input,"POST"));}
                }
                check.put("passed",true);passed++;
            }catch(Exception failure){check.put("passed",false);check.put("error",failure.toString());}check.put("durationMillis",android.os.SystemClock.elapsedRealtime()-started);checks.put(check);}
            report.put("after",metrics());report.put("passed",passed==4*rounds&&!cancelled);report.put("completed",checks.length());report.put("passedChecks",passed);
        }catch(Exception error){try{report.put("passed",false);report.put("fatal",error.toString());}catch(Exception ignored){}}
        finally{try{report.put("checks",checks);report.put("androidApi",android.os.Build.VERSION.SDK_INT);report.put("cancelled",cancelled);write(report);if(runId!=null&&done.compareAndSet(false,true))sendBroadcast(new Intent("com.ccs.sprig.fixture.PROTOCOL_DONE").setPackage("com.ccs.sprig").putExtra("run_id",runId).putExtra("result",report.toString()));runOnUiThread(()->status.setText(report.toString()));}catch(Exception error){runOnUiThread(()->status.setText("Fixture report failed: "+error));}worker.shutdown();}
    }
    private static Object rssBytes(){
        try(java.io.BufferedReader input=new java.io.BufferedReader(new java.io.FileReader("/proc/self/status"))){for(int i=0;i<128;i++){String line=input.readLine();if(line==null)break;if(line.startsWith("VmRSS:")){String[] values=line.trim().split("\\s+");return Math.multiplyExact(Long.parseLong(values[1]),1024L);}}}catch(java.io.IOException|RuntimeException unavailable){}return JSONObject.NULL;
    }
    private static JSONObject metrics()throws Exception{
        JSONObject result=new JSONObject();Runtime runtime=Runtime.getRuntime();result.put("heapUsedBytes",runtime.totalMemory()-runtime.freeMemory());result.put("heapMaxBytes",runtime.maxMemory());result.put("processCpuMillis",android.os.Process.getElapsedCpuTime());result.put("threads",count("/proc/self/task"));result.put("fds",count("/proc/self/fd"));android.os.Debug.MemoryInfo memory=new android.os.Debug.MemoryInfo();android.os.Debug.getMemoryInfo(memory);result.put("pssKiB",memory.getTotalPss());result.put("rssBytes",rssBytes());return result;
    }
    private static int count(String path){String[] entries=new File(path).list();return entries==null?-1:entries.length;}
    private SSLSocket connect(SSLContext context,String ip,String alpn)throws Exception{
        Socket plain=new Socket();sockets.add(plain);try{plain.connect(new InetSocketAddress(ip,8443),10000);plain.setSoTimeout(15000);SSLSocket tls=(SSLSocket)context.getSocketFactory().createSocket(plain,HOST,8443,true);sockets.remove(plain);sockets.add(tls);SSLParameters parameters=tls.getSSLParameters();parameters.setEndpointIdentificationAlgorithm("HTTPS");parameters.setServerNames(Collections.singletonList(new SNIHostName(HOST)));Alpn.configure(parameters,alpn);tls.setSSLParameters(parameters);tls.startHandshake();return tls;}catch(Exception error){sockets.remove(plain);plain.close();throw error;}
    }
    private void websocket(SSLSocket tls,BufferedInputStream input,String path)throws Exception{
        HttpCodec.Message request=new HttpCodec.Message();request.startLine="GET "+path+" HTTP/1.1";request.set("Host",HOST+":8443");request.set("Upgrade","websocket");request.set("Connection","Upgrade");request.set("Sec-WebSocket-Version","13");byte[] nonce=new byte[16];new SecureRandom().nextBytes(nonce);request.set("Sec-WebSocket-Key",Base64.encodeToString(nonce,Base64.NO_WRAP));request.writeTo(tls.getOutputStream());HttpCodec.Message upgrade=HttpCodec.readWebSocketResponse(input);require(upgrade!=null,"Missing WebSocket upgrade");WebSocketHandshake.validateResponse(request,upgrade);
        byte[] body=payload();WebSocketFrames.write(tls.getOutputStream(),true,true,2,body,new SecureRandom());WebSocketFrames.Frame echo=WebSocketFrames.read(input,false);require(echo!=null&&echo.opcode==2&&Arrays.equals(body,echo.payload),"WSS binary echo mismatch");WebSocketFrames.write(tls.getOutputStream(),true,true,8,new byte[]{3,(byte)232},new SecureRandom());WebSocketFrames.Frame close=WebSocketFrames.read(input,false);require(close!=null&&close.opcode==8,"WSS close barrier failed");
    }
    private static HttpCodec.Message request(String path){HttpCodec.Message message=new HttpCodec.Message();message.startLine="POST "+path+" HTTP/1.1";message.set("Host",HOST+":8443");message.body=payload();HttpCodec.normalizeLength(message,false);return message;}
    private static byte[] payload(){byte[] body=new byte[16384];for(int i=0;i<body.length;i++)body[i]=(byte)(i*17);return body;}
    private static void verify(HttpCodec.Message response)throws Exception{require(response!=null&&response.status()==200&&Arrays.equals(payload(),response.body),"HTTP status or binary response mismatch");}
    private static void require(boolean okay,String message)throws java.io.IOException{if(!okay)throw new java.io.IOException(message);}
    private void write(JSONObject result)throws Exception{File target=new File(getFilesDir(),"protocol-result.json");try(FileOutputStream out=new FileOutputStream(target)){out.write(result.toString(2).getBytes(StandardCharsets.UTF_8));out.getFD().sync();}}
    @Override public void onDestroy(){cancelled=true;worker.shutdownNow();Http3Client client=quic;if(client!=null)client.close();for(Socket socket:sockets)try{socket.close();}catch(Exception ignored){}sockets.clear();super.onDestroy();}
}
