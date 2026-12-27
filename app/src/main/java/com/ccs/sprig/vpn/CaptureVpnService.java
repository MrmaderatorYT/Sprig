package com.ccs.sprig.vpn;

import com.ccs.sprig.ui.UiText;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.service.notification.StatusBarNotification;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.DatagramSocket;
import java.net.Socket;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import com.ccs.sprig.core.net.LatestTaskExecutor;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import com.ccs.sprig.SprigApp;
import com.ccs.sprig.R;
import com.ccs.sprig.core.proxy.ProxyServer;
import com.ccs.sprig.core.tunnel.TunEngine;
import com.ccs.sprig.core.http3.Http3Gateway;
import com.ccs.sprig.ui.MainActivity;

/** User-started local VPN. There is no remote VPN endpoint and no traffic upload. */
public final class CaptureVpnService extends VpnService {
    public static final String ACTION_START="com.ccs.sprig.vpn.START";
    public static final String ACTION_STOP="com.ccs.sprig.vpn.STOP";
    public static final String ACTION_STATE="com.ccs.sprig.vpn.STATE";
    private static final String CHANNEL="capture";
    /** The loopback proxy is shared with the in-app browser; capture releases only its own hold. */
    private static final String PROXY_OWNER="vpn";
    private static final int NOTIFICATION_ID=11;
    private static final Object CAPTURE_LOCK=new Object();
    private static volatile CaptureVpnService current;
    /** The service object of this process from onCreate to onDestroy, whether or not it captures. */
    private static volatile CaptureVpnService created;
    private static volatile boolean active;
    private static volatile String error="";
    private static volatile long previousUp,previousDown;
    private final LatestTaskExecutor lifecycle=new LatestTaskExecutor("sprig-vpn-lifecycle");
    private final AtomicLong generation=new AtomicLong();
    // Command generations change on user requests; engine epochs change only when ownership changes.
    private final Object commandLock=new Object();
    private final AtomicLong engineEpoch=new AtomicLong();
    private final AtomicReference<EngineFailure> fatalFailure=new AtomicReference<>();
    private volatile boolean desiredStart;
    private volatile int latestStartId;
    private volatile long handledGeneration;
    private volatile CaptureHandle engine;
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback networkCallback;
    private String networkSignature;
    private volatile boolean networkWaiting, restartForNetwork;
    private volatile boolean destroyed;
    interface CaptureHandle {void start();void close();long bytesUp();long bytesDown();}
    interface CaptureFactory {CaptureHandle create(long command,TunEngine.Listener listener)throws Exception;}
    private CaptureFactory captureFactory=this::createCapture;
    void setCaptureFactory(CaptureFactory factory){if(factory==null)throw new NullPointerException("factory");captureFactory=factory;}
    private static final class EngineFailure {final long epoch;final Exception error;EngineFailure(long epoch,Exception error){this.epoch=epoch;this.error=error;}}
    private ParcelFileDescriptor descriptor;

    public static boolean isRunning() { return active; }
    public static String lastError() { return error; }
    public static long bytesUp() { CaptureVpnService service=current; CaptureHandle e=service==null ? null:service.engine; return e==null ? previousUp:e.bytesUp(); }
    public static long bytesDown() { CaptureVpnService service=current; CaptureHandle e=service==null ? null:service.engine; return e==null ? previousDown:e.bytesDown(); }
    public static boolean protectSocket(Socket socket) {
        CaptureVpnService service=current;
        return service==null || service.protect(socket);
    }
    public static boolean protectSocket(DatagramSocket socket) {
        CaptureVpnService service=current;
        return service==null || service.protect(socket);
    }

    /**
     * Removes a foreground record left by a process that died while capturing.
     *
     * <p>After a crash during capture, Android 15 kept this service's record with no process and its ongoing
     * "capture active" notification, although the VPN itself was gone (device session of 22 December 2026). Call
     * this only from {@code Application.onCreate}: no service object can exist in the new process yet, so a posted
     * capture notification can only belong to a dead process. A service that is still starting has not posted
     * one, and is left alone.
     *
     * @return whether a stale record was asked to stop
     */
    public static boolean clearStaleForeground(Context context) {
        if (created != null) return false;
        NotificationManager notifications = context.getSystemService(NotificationManager.class);
        if (notifications == null) return false;
        boolean stale = false;
        try {
            for (StatusBarNotification posted : notifications.getActiveNotifications()) {
                if (posted.getId() == NOTIFICATION_ID && posted.getTag() == null) { stale = true; break; }
            }
        } catch (RuntimeException unavailable) {
            return false;
        }
        if (!stale) return false;
        try {
            context.stopService(new Intent(context, CaptureVpnService.class));
            return true;
        } catch (RuntimeException refused) {
            return false;
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        created = this;
        NotificationChannel channel=new NotificationChannel(CHANNEL,UiText.get(R.string.ui_traffic_capture_c0e94),NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(UiText.get(R.string.ui_local_vpn_capture_status_and_stop_control_b4640));
        channel.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        observeNetworks();
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        synchronized(commandLock){
            latestStartId=startId;
            boolean wasStarting=desiredStart;
            desiredStart=intent!=null&&ACTION_START.equals(intent.getAction());
            if(desiredStart&&!wasStarting){networkWaiting=false;restartForNetwork=false;}
            if(desiredStart){
                Notification notice=notification(UiText.get(R.string.ui_starting_local_capture_1552f));
                if(Build.VERSION.SDK_INT>=34)startForeground(NOTIFICATION_ID,notice,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
                else startForeground(NOTIFICATION_ID,notice);
            }
            long token=generation.incrementAndGet();
            lifecycle.executeLatest(()->reconcile(token,startId));
        }
        return START_NOT_STICKY;
    }
    private void reconcile(long token,int startId){
        synchronized(CAPTURE_LOCK){
            if(token!=generation.get())return;
            handledGeneration=token;
            EngineFailure pending=fatalFailure.get();
            if(!desiredStart){
                if(pending!=null&&pending.epoch==engineEpoch.get()&&current==this)error=message(pending.error);
                shutdownCaptureLocked(true,token);stopLatest(token,startId);return;
            }
            if(networkWaiting&&engine!=null){
                // Retain the TUN while offline rather than deliberately allowing a bypass.
                current=this;active=true;restartForNetwork=false;
                updateNotification(getString(R.string.vpn_waiting_network));notifyState();return;
            }
            if(active&&current==this&&pending==null&&!restartForNetwork){updateNotification(UiText.get(R.string.ui_capturing_ipv4_traffic_locally_ipv6_blocked_a22ce));return;}
            try{
                shutdownCaptureLocked(false,token);
                if(token!=generation.get()||!desiredStart)return;
                if(current!=null&&current!=this){CaptureVpnService old=current;old.generation.incrementAndGet();old.shutdownCapture(false);}
                boolean migrating=restartForNetwork;
                restartForNetwork=false;
                current=this;error="";
                if(!migrating){previousUp=0;previousDown=0;}
                long epoch=engineEpoch.incrementAndGet();
                CaptureHandle created=captureFactory.create(token,failure->onEngineFailure(epoch,failure));engine=created;
                if(token!=generation.get()||!desiredStart){finishSupersededStartup(token,startId,epoch);return;}
                created.start();
                if(token!=generation.get()||!desiredStart){finishSupersededStartup(token,startId,epoch);return;}
                EngineFailure immediate=fatalFailure.get();
                if(immediate!=null&&immediate.epoch==epoch){error=message(immediate.error);shutdownCaptureLocked(true,token);stopLatest(token,startId);return;}
                active=true;updateNotification(UiText.get(R.string.ui_capturing_ipv4_traffic_locally_ipv6_blocked_a22ce));notifyState();
            }catch(Exception failure){
                if(token!=generation.get()){shutdownCaptureLocked(false,token);return;}
                error=message(failure);shutdownCaptureLocked(true,token);stopLatest(token,startId);
            }
        }
    }
    private void finishSupersededStartup(long token,int startId,long epoch){
        EngineFailure pending=fatalFailure.get();
        boolean failed=token==generation.get()&&pending!=null&&pending.epoch==epoch;
        if(failed)error=message(pending.error);
        shutdownCaptureLocked(failed,token);if(failed)stopLatest(token,startId);
    }
    private void onEngineFailure(long epoch,Exception failure){
        synchronized(commandLock){
            if(current!=this||engineEpoch.get()!=epoch||!desiredStart)return;
            if(!fatalFailure.compareAndSet(null,new EngineFailure(epoch,failure)))return;
            long token=generation.get();
            // An already handled START is running this failed engine. A newer pending START may restart it.
            if(handledGeneration==token)desiredStart=false;
            int startId=latestStartId;
            lifecycle.executeLatest(()->reconcile(token,startId));
        }
    }
    private void stopLatest(long token,int startId){synchronized(commandLock){if(token==generation.get()&&startId==latestStartId)stopSelf(startId);}}
    private static String message(Exception failure){return failure.getMessage()==null?failure.getClass().getSimpleName():failure.getMessage();}
    private void checkStarting(long command)throws java.io.InterruptedIOException{if(command!=generation.get()||!desiredStart)throw new java.io.InterruptedIOException(UiText.get(R.string.ui_capture_startup_superseded_659ca));}
    private CaptureHandle createCapture(long command,TunEngine.Listener fatalListener)throws Exception{
            SprigApp app=SprigApp.get();SharedPreferences preferences=app.getPreferences();ProxyServer proxy=app.acquireProxy(PROXY_OWNER);checkStarting(command);
            Intent configure=new Intent(this,MainActivity.class);
            PendingIntent configureIntent=PendingIntent.getActivity(this,0,configure,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            Builder builder=new Builder().setSession(UiText.get(R.string.ui_sprig_local_inspection_5c7c0))
                    .setMtu(1500).setBlocking(true)
                    .setConfigureIntent(configureIntent);
            UnderlyingNetworkConfig.read(connectivity).configure(builder);
            if(Build.VERSION.SDK_INT>=29) builder.setMetered(false);
            Set<String> selected=new HashSet<>(preferences.getStringSet("selected_apps",Collections.emptySet()));
            selected.remove(getPackageName());
            if(selected.isEmpty()) builder.addDisallowedApplication(getPackageName());
            else {
                int allowed=0;
                for(String packageName:selected) {
                    try { builder.addAllowedApplication(packageName); allowed++; }
                    catch(PackageManager.NameNotFoundException ignored) { }
                }
                if(allowed==0) throw new IllegalStateException(UiText.get(R.string.ui_the_selected_apps_are_no_longer_installed_update_the_ap_c7661));
            }
            descriptor=builder.establish();
            if(descriptor==null) throw new IllegalStateException(UiText.get(R.string.ui_vpn_permission_was_not_granted_start_capture_again_and_28802));
            checkStarting(command);
            FileInputStream input=new FileInputStream(descriptor.getFileDescriptor());
            FileOutputStream output=new FileOutputStream(descriptor.getFileDescriptor());
            TunEngine created=new TunEngine(input,output,new TunEngine.SocketProtector(){
                @Override public boolean protect(Socket socket){return CaptureVpnService.this.protect(socket);}
                @Override public boolean protect(DatagramSocket socket){return CaptureVpnService.this.protect(socket);}
            },proxy.getPort(),preferences.getBoolean("blocked_quic",true),fatalListener);
            CaptureHandle handle=new CaptureHandle(){public void start(){created.start();}public void close(){created.close();}public long bytesUp(){return created.bytesUp();}public long bytesDown(){return created.bytesDown();}};
            // Publish ownership before later configuration can fail, so startup cleanup closes the selector too.
            engine=handle;
            if(preferences.getBoolean("http3",true)) {
                int flowLimit=Runtime.getRuntime().maxMemory()<=256L*1024*1024?2:4;
                created.setDatagramHandler(new Http3Gateway(proxy,CaptureVpnService::protectSocket,flowLimit));
            }
            return handle;
    }
    private void shutdownCapture(){shutdownCapture(true);}
    private void shutdownCapture(boolean removeNotification){synchronized(CAPTURE_LOCK){shutdownCaptureLocked(removeNotification,generation.get());}}
    private void shutdownCaptureLocked(boolean removeNotification,long command){
        boolean owner=current==this;
        engineEpoch.incrementAndGet();fatalFailure.set(null);
        if(owner)active=false;
        CaptureHandle stopping=engine;engine=null;
        if(stopping!=null){
            if(owner){previousUp=stopping.bytesUp();previousDown=stopping.bytesDown();}
            if(descriptor!=null)try{descriptor.close();}catch(Exception ignored){}
            stopping.close();
        }
        if(descriptor!=null){try{descriptor.close();}catch(Exception ignored){}descriptor=null;}
        SprigApp app=SprigApp.get();if(owner&&app!=null){app.getInterceptor().cancelAll();app.releaseProxy(PROXY_OWNER);}
        if(owner)current=null;
        if(removeNotification)synchronized(commandLock){if(command==generation.get()&&(owner||current==null))stopForeground(STOP_FOREGROUND_REMOVE);}
        notifyState();
    }
    private Notification notification(String text) {
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,CaptureVpnService.class).setAction(ACTION_STOP),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_shield)
                .setContentTitle(UiText.get(R.string.ui_sprig_capture_is_active_518c7)).setContentText(text)
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(R.drawable.ic_shield,UiText.get(R.string.ui_stop_9e253),stop).build())
                .setCategory(Notification.CATEGORY_SERVICE).build();
    }
    private void updateNotification(String text) { getSystemService(NotificationManager.class).notify(NOTIFICATION_ID,notification(text)); }
    /** Observe physical Internet networks, never this VPN's own changing capabilities. */
    private void observeNetworks() {
        connectivity=getSystemService(ConnectivityManager.class);
        if(connectivity==null)return;
        networkSignature=physicalSignature();
        networkCallback=new ConnectivityManager.NetworkCallback(){
            @Override public void onAvailable(Network n){physicalChanged();}
            @Override public void onLost(Network n){physicalChanged();}
            @Override public void onCapabilitiesChanged(Network n,NetworkCapabilities c){physicalChanged();}
            @Override public void onLinkPropertiesChanged(Network n,LinkProperties p){physicalChanged();}
        };
        try{connectivity.registerNetworkCallback(new NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),networkCallback);}
        catch(RuntimeException unavailable){networkCallback=null;}
    }
    private String physicalSignature(){
        return UnderlyingNetworkConfig.read(connectivity).signature;
    }
    private void physicalChanged(){
        String signature=physicalSignature();
        synchronized(commandLock){
            if(destroyed||signature.equals(networkSignature))return;
            networkSignature=signature;
            if(current!=this||!desiredStart)return;
            networkChanged(!signature.isEmpty());
        }
    }
    /** Kept separate for deterministic lifecycle tests; no automatic restart after Stop/revoke. */
    void networkChanged(boolean available){
        synchronized(commandLock){
            if(destroyed||current!=this||!desiredStart)return;
            networkWaiting=!available;restartForNetwork=true;
            long token=generation.incrementAndGet();int id=latestStartId;
            lifecycle.executeLatest(()->reconcile(token,id));
        }
    }
    private void notifyState() { sendBroadcast(new Intent(ACTION_STATE).setPackage(getPackageName())); }
    @Override public void onRevoke(){
        synchronized(commandLock){desiredStart=false;long token=generation.incrementAndGet();int id=latestStartId;lifecycle.executeLatest(()->reconcile(token,id));}
        // Cleanup/stopSelf is serialized above; VpnService's default synchronous stop must not race a newer START.
    }
    @Override public void onDestroy(){
        synchronized(commandLock){destroyed=true;desiredStart=false;generation.incrementAndGet();lifecycle.closeAfter(this::shutdownCapture);}
        if(networkCallback!=null&&connectivity!=null)try{connectivity.unregisterNetworkCallback(networkCallback);}catch(RuntimeException ignored){}
        if(created==this)created=null;
        super.onDestroy();
    }
}
