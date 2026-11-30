package com.ccs.sprig.validation;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.VpnService;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Base64;
import androidx.core.content.ContextCompat;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.InterceptController;
import com.ccs.sprig.core.http3.Http3Client;
import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.model.SessionStore;
import com.ccs.sprig.core.proxy.ProxyServer;
import com.ccs.sprig.core.proxy.SocketProtector;
import com.ccs.sprig.core.websocket.WebSocketHub;
import com.ccs.sprig.ui.MainActivity;
import com.ccs.sprig.vpn.CaptureVpnService;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.json.JSONArray;
import org.json.JSONObject;

/** Test-APK-only trust injection, then separate fixture UID → real Android TUN → MITM → LAN origin. */
public final class VpnProtocolInstrumentation extends Instrumentation {
    private static final String HOST="sprig.fixture.test",FIXTURE="com.ccs.sprig.fixture";
    private Bundle arguments;private Context context;private final AtomicBoolean completed=new AtomicBoolean(),terminating=new AtomicBoolean();
    private final Object cleanupLock=new Object();private ProxyServer fixtureOwner,previousOwner;private Field ownerField;private File fixtureDirectory;private boolean startRequested;
    private java.util.concurrent.ScheduledExecutorService watchdog;
    @Override public void onCreate(Bundle args){super.onCreate(args);arguments=args==null?new Bundle():args;start();}
    @Override public void onStart(){context=getTargetContext();JSONObject report=new JSONObject();long started=SystemClock.elapsedRealtime();watchdog=java.util.concurrent.Executors.newSingleThreadScheduledExecutor();watchdog.schedule(()->{terminating.set(true);JSONObject failure=error("Absolute 150-second VPN protocol watchdog expired");try{cleanupOwned();}catch(Exception cleanup){try{failure.put("cleanupError",cleanup.toString());}catch(Exception ignored){}}finishReport(failure);},150,java.util.concurrent.TimeUnit.SECONDS);
        try{
            if(Boolean.parseBoolean(arguments.getString("cleanup","false"))){restoreBackup();report.put("passed",true);report.put("cleanupOnly",true);}
            else runProtocols(report);
            report.put("elapsedMillis",SystemClock.elapsedRealtime()-started);report.put("testOnlyTrustInjection",true);report.put("package",context.getPackageName());android.content.pm.PackageInfo installed=context.getPackageManager().getPackageInfo(context.getPackageName(),0);report.put("versionName",installed.versionName);report.put("versionCode",android.os.Build.VERSION.SDK_INT>=28?installed.getLongVersionCode():installed.versionCode);report.put("targetApkSha256",apkHash());
            finishReport(report);
        }catch(Throwable failure){try{report.put("passed",false);report.put("fatal",failure.toString());cleanupOwned();}catch(Throwable cleanup){try{report.put("cleanupError",cleanup.toString());}catch(Exception ignored){}}finishReport(report);}
    }
    private void runProtocols(JSONObject report)throws Exception{
        SprigApp app=SprigApp.get();require(!CaptureVpnService.isRunning(),"Stop current capture before fixture validation");require(!app.getInterceptor().isEnabled(),"Disable interception before fixture validation");require(VpnService.prepare(context)==null,"Grant standard Android VPN consent in Sprig first; no consent bypass is performed");require(!backupFile().exists(),"Earlier settings snapshot exists: run with -e cleanup true first");
        int rounds=Integer.parseInt(arguments.getString("rounds","1"));require(rounds>=1&&rounds<=10,"Use 1–10 protocol rounds");report.put("rounds",rounds);report.put("before",metrics());String ip=arguments.getString("ip"),token=arguments.getString("token"),certificate=arguments.getString("originCa");require(ip!=null&&ip.matches("[0-9.]{7,15}")&&InetAddress.getByName(ip).isSiteLocalAddress(),"Explicit private IPv4 required");require(token!=null&&token.matches("[A-Za-z0-9_-]{12,64}"),"Explicit fixture token required");require(certificate!=null&&certificate.length()<8192,"Explicit bounded origin CA DER required");
        KeyStore trust=KeyStore.getInstance(KeyStore.getDefaultType());trust.load(null);trust.setCertificateEntry("origin-fixture",CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(Base64.decode(certificate,Base64.DEFAULT))));TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());managers.init(trust);SSLContext tls=SSLContext.getInstance("TLS");tls.init(null,managers.getTrustManagers(),null);
        context.getPackageManager().getApplicationInfo(FIXTURE,0);SharedPreferences preferences=app.getPreferences();
        ProxyServer previous=app.getProxy();Field owner=null;for(Field candidate:SprigApp.class.getDeclaredFields())if(candidate.getType()==ProxyServer.class){require(owner==null,"Ambiguous proxy field");owner=candidate;}require(owner!=null,"Proxy owner field not found");owner.setAccessible(true);
        File directory=new File(context.getNoBackupFilesDir(),"protocol-validation-"+UUID.randomUUID());
        java.lang.reflect.Constructor<ProxyServer> constructor=ProxyServer.class.getDeclaredConstructor(SessionStore.class,InterceptController.class,File.class,SocketProtector.class,javax.net.ssl.SSLSocketFactory.class);constructor.setAccessible(true);
        ProxyServer fixture=constructor.newInstance(app.getStore(),app.getInterceptor(),directory,(SocketProtector)CaptureVpnService::protectSocket,tls.getSocketFactory());fixture.setHttp3Client(new Http3Client(CaptureVpnService::protectSocket,trust));
        Field field=owner;long since=System.currentTimeMillis();
        synchronized(cleanupLock){require(!terminating.get(),"Validation has timed out");fixtureOwner=fixture;previousOwner=previous;ownerField=field;fixtureDirectory=directory;}
        try{
            synchronized(cleanupLock){require(!terminating.get(),"Validation has timed out");saveBackup(preferences);
            require(preferences.edit().putStringSet("selected_apps",new HashSet<>(Collections.singleton(FIXTURE))).putString("scope",HOST).putBoolean("mitm",true).putBoolean("http3",true).putBoolean("blocked_quic",true).commit(),"Cannot set fixture-only capture preferences");field.set(app,fixture);app.applySettings();}
            context.startActivity(new Intent(context,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));SystemClock.sleep(1000);waitForIdleSync();Intent service=new Intent(context,CaptureVpnService.class).setAction(CaptureVpnService.ACTION_START);synchronized(cleanupLock){require(!terminating.get(),"Validation has timed out");startRequested=true;context.startForegroundService(service);}awaitRunning(true,20000);
            String runId=UUID.randomUUID().toString().replace("-","");AtomicReference<String> result=new AtomicReference<>();BroadcastReceiver receiver=new BroadcastReceiver(){@Override public void onReceive(Context ignored,Intent intent){if(runId.equals(intent.getStringExtra("run_id"))){String value=intent.getStringExtra("result");if(value!=null&&value.length()<65536)result.compareAndSet(null,value);}}};
            IntentFilter completedFilter=new IntentFilter("com.ccs.sprig.fixture.PROTOCOL_DONE");
            // The separate fixture UID sends this explicit, run-id checked result.
            ContextCompat.registerReceiver(context,receiver,completedFilter,ContextCompat.RECEIVER_EXPORTED);
            try{
                context.startActivity(new Intent().setClassName(FIXTURE,FIXTURE+".ProtocolFixtureActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_MULTIPLE_TASK).putExtra("ip",ip).putExtra("rounds",rounds).putExtra("token",token).putExtra("ca",Base64.encodeToString(fixture.getAuthority().certificateDer(),Base64.NO_WRAP)).putExtra("run_id",runId));
                long until=SystemClock.elapsedRealtime()+100000;while(result.get()==null&&SystemClock.elapsedRealtime()<until&&!terminating.get()&&!completed.get())SystemClock.sleep(25);require(result.get()!=null,"Separate fixture client did not complete in 100s");JSONObject client=new JSONObject(result.get());report.put("client",client);require(client.getBoolean("passed")&&client.getBoolean("vpnTransportAtStart")&&client.getInt("passedChecks")==4*rounds,"Separate protocol fixture reported failure: "+client);
            }finally{context.unregisterReceiver(receiver);}
            Set<String> captured=new HashSet<>();JSONArray captures=new JSONArray();long until=SystemClock.elapsedRealtime()+10000;
            do{
                captured.clear();captures=new JSONArray();for(Exchange exchange:app.getStore().snapshot())if(exchange.timeMillis>=since&&(exchange.url.startsWith("https://"+HOST+":8443/sprig-protocol")||exchange.url.startsWith("wss://"+HOST+":8443/sprig-protocol"))&&exchange.url.contains("token="+token)){
                    String protocol=exchange.status==101?"WSS":exchange.protocol;require(exchange.error==null||exchange.error.isEmpty(),"Captured transport error: "+exchange.error);
                    if(exchange.status!=101)require(exchange.status==200&&Arrays.equals(payload(),exchange.requestBody)&&Arrays.equals(payload(),exchange.responseBody),"Captured binary HTTP request/response mismatch");
                    captured.add(protocol);JSONObject capture=new JSONObject();capture.put("protocol",protocol);capture.put("upstreamProtocol",exchange.upstreamProtocol);capture.put("status",exchange.status);captures.put(capture);
                }
                if(captured.containsAll(Arrays.asList("HTTP/1.1","HTTP/2","HTTP/3","WSS")))break;SystemClock.sleep(50);
            }while(SystemClock.elapsedRealtime()<until);
            require(captured.containsAll(Arrays.asList("HTTP/1.1","HTTP/2","HTTP/3","WSS")),"Missing VPN capture protocols: "+captured);
            boolean binary=false;for(WebSocketHub.Session session:fixture.getWebSockets().sessions())for(WebSocketHub.Message message:fixture.getWebSockets().messages(session.id))if(message.direction.equals(WebSocketHub.SERVER_TO_CLIENT)&&message.opcode==2&&Arrays.equals(payload(),message.payload))binary=true;require(binary,"Missing captured WSS binary echo");
            report.put("after",metrics());report.put("captures",captures);report.put("vpnBytesUp",CaptureVpnService.bytesUp());report.put("vpnBytesDown",CaptureVpnService.bytesDown());report.put("passed",true);report.put("path","separate fixture UID → actual Android VpnService TUN → Sprig TLS/H2/H3/WSS MITM → explicit private-LAN fixture");report.put("androidApi",android.os.Build.VERSION.SDK_INT);report.put("debuggable",(context.getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0);
        }finally{cleanupOwned();}
    }
    private void cleanupOwned()throws Exception{
        synchronized(cleanupLock){
            if(fixtureOwner!=null){
                ProxyServer owned=fixtureOwner;boolean installed=ownerField.get(SprigApp.get())==owned;
                try{if(installed&&startRequested){stop();awaitRunning(false,15000);}}
                finally{try{if(installed)ownerField.set(SprigApp.get(),previousOwner);}finally{owned.stop();fixtureOwner=null;startRequested=false;}}
            }
            restoreBackup();if(fixtureDirectory!=null){delete(fixtureDirectory);fixtureDirectory=null;}
        }
    }
    private void saveBackup(SharedPreferences preferences)throws Exception{JSONObject snapshot=new JSONObject();for(String key:new String[]{"scope","mitm","http3","blocked_quic"}){snapshot.put(key+"Present",preferences.contains(key));if(key.equals("scope"))snapshot.put(key,preferences.getString(key,""));else snapshot.put(key,preferences.getBoolean(key,true));}snapshot.put("appsPresent",preferences.contains("selected_apps"));snapshot.put("apps",new JSONArray(preferences.getStringSet("selected_apps",Collections.emptySet())));try(FileOutputStream out=new FileOutputStream(backupFile())){out.write(snapshot.toString().getBytes(StandardCharsets.UTF_8));out.getFD().sync();}}
    private File backupFile(){return new File(context.getFilesDir(),"protocol-validation-settings.json");}
    private void restoreBackup()throws Exception{
        File backup=backupFile();if(!backup.exists())return;require(backup.length()<65536,"Settings backup exceeds cap");byte[] bytes=new byte[(int)backup.length()];try(java.io.DataInputStream in=new java.io.DataInputStream(new java.io.FileInputStream(backup))){in.readFully(bytes);}JSONObject snapshot=new JSONObject(new String(bytes,StandardCharsets.UTF_8));SharedPreferences preferences=SprigApp.get().getPreferences();
        // A failed preference commit leaves the original settings untouched. Remove only our stale backup.
        if(matchesOriginal(preferences,snapshot)){require(backup.delete(),"Cannot remove unchanged settings backup");return;}
        require(preferences.getString("scope","").equals(HOST)&&preferences.getStringSet("selected_apps",Collections.emptySet()).equals(Collections.singleton(FIXTURE)),"Refusing restore after settings changed outside fixture");stop();awaitRunning(false,15000);
        SharedPreferences.Editor restore=preferences.edit();for(String key:new String[]{"scope","mitm","http3","blocked_quic"}){if(!snapshot.getBoolean(key+"Present"))restore.remove(key);else if(key.equals("scope"))restore.putString(key,snapshot.getString(key));else restore.putBoolean(key,snapshot.getBoolean(key));}if(snapshot.getBoolean("appsPresent")){Set<String> apps=new HashSet<>();JSONArray values=snapshot.getJSONArray("apps");for(int i=0;i<values.length();i++)apps.add(values.getString(i));restore.putStringSet("selected_apps",apps);}else restore.remove("selected_apps");require(restore.commit(),"Cannot restore original settings");SprigApp.get().applySettings();require(backup.delete(),"Cannot remove restored backup");
    }
    private static boolean matchesOriginal(SharedPreferences preferences,JSONObject snapshot)throws Exception{
        for(String key:new String[]{"scope","mitm","http3","blocked_quic"}){if(preferences.contains(key)!=snapshot.getBoolean(key+"Present"))return false;if(key.equals("scope")){if(!preferences.getString(key,"").equals(snapshot.getString(key)))return false;}else if(preferences.getBoolean(key,true)!=snapshot.getBoolean(key))return false;}
        if(preferences.contains("selected_apps")!=snapshot.getBoolean("appsPresent"))return false;Set<String> apps=new HashSet<>();JSONArray values=snapshot.getJSONArray("apps");for(int i=0;i<values.length();i++)apps.add(values.getString(i));return apps.equals(preferences.getStringSet("selected_apps",Collections.emptySet()));
    }
    private void stop(){context.startService(new Intent(context,CaptureVpnService.class).setAction(CaptureVpnService.ACTION_STOP));}
    private void awaitRunning(boolean expected,long millis)throws Exception{long until=SystemClock.elapsedRealtime()+millis;while((CaptureVpnService.isRunning()!=expected||!expected&&SprigApp.get().getProxy().getPort()!=-1)&&SystemClock.elapsedRealtime()<until)SystemClock.sleep(25);require(CaptureVpnService.isRunning()==expected,"VPN did not become "+expected+": "+CaptureVpnService.lastError());}
    private void finishReport(JSONObject report){if(!completed.compareAndSet(false,true))return;Bundle output=new Bundle();try{try(FileOutputStream out=new FileOutputStream(new File(context.getFilesDir(),"vpn-protocol-result.json"))){out.write(report.toString(2).getBytes(StandardCharsets.UTF_8));out.getFD().sync();}output.putString("summary",report.toString());}catch(Exception error){output.putString("fatal",error.toString());}finally{watchdog.shutdownNow();finish(report.optBoolean("passed")?Activity.RESULT_OK:Activity.RESULT_CANCELED,output);}}
    private String apkHash()throws Exception{
        java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");try(java.io.InputStream input=new java.io.FileInputStream(context.getApplicationInfo().sourceDir)){byte[] buffer=new byte[16384];int count;long total=0;while((count=input.read(buffer))!=-1){total+=count;require(total<=128L*1024*1024,"APK exceeds validation hashing cap");digest.update(buffer,0,count);}}StringBuilder text=new StringBuilder();for(byte value:digest.digest())text.append(String.format(java.util.Locale.ROOT,"%02x",value&255));return text.toString();
    }
    private static Object rssBytes(){
        try(java.io.BufferedReader input=new java.io.BufferedReader(new java.io.FileReader("/proc/self/status"))){for(int i=0;i<128;i++){String line=input.readLine();if(line==null)break;if(line.startsWith("VmRSS:")){String[] values=line.trim().split("\\s+");return Math.multiplyExact(Long.parseLong(values[1]),1024L);}}}catch(java.io.IOException|RuntimeException unavailable){}return JSONObject.NULL;
    }
    private static JSONObject metrics()throws Exception{
        JSONObject result=new JSONObject();Runtime runtime=Runtime.getRuntime();result.put("heapUsedBytes",runtime.totalMemory()-runtime.freeMemory());result.put("heapMaxBytes",runtime.maxMemory());result.put("processCpuMillis",android.os.Process.getElapsedCpuTime());String[] threads=new File("/proc/self/task").list(),fds=new File("/proc/self/fd").list();result.put("threads",threads==null?-1:threads.length);result.put("fds",fds==null?-1:fds.length);android.os.Debug.MemoryInfo memory=new android.os.Debug.MemoryInfo();android.os.Debug.getMemoryInfo(memory);result.put("pssKiB",memory.getTotalPss());result.put("rssBytes",rssBytes());return result;
    }
    private static JSONObject error(String message){JSONObject result=new JSONObject();try{result.put("passed",false);result.put("fatal",message);}catch(Exception ignored){}return result;}
    private static void require(boolean okay,String message)throws java.io.IOException{if(!okay)throw new java.io.IOException(message);}
    private static byte[] payload(){byte[] bytes=new byte[16384];for(int i=0;i<bytes.length;i++)bytes[i]=(byte)(i*17);return bytes;}
    private static void delete(File path){File[] entries=path.listFiles();if(entries!=null)for(File entry:entries)delete(entry);path.delete();}
}
