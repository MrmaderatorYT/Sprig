package com.ccs.sprig.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Debug;
import android.os.SystemClock;
import android.view.Choreographer;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.vpn.CaptureVpnService;
import com.google.android.material.button.MaterialButton;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

/** Explicit, local-only bounded resource sampling. No traffic contents or identifiers in reports. */
public final class DiagnosticsActivity extends AppCompatActivity {
    private static final int EXPORT=81,MAX_SAMPLES=31;
    private final ScheduledThreadPoolExecutor worker=new ScheduledThreadPoolExecutor(1,r->{Thread t=new Thread(r,"sprig-diagnostics");t.setDaemon(true);return t;});
    private final AtomicBoolean running=new AtomicBoolean(),finishing=new AtomicBoolean();
    private ScheduledFuture<?> sampling;
    private TextView summary;private MaterialButton start,stop,export;
    private volatile String report;
    private volatile JSONArray samples;private long began,cpuBegan;private int frames,longFrames;private long lastFrame;
    private volatile int frameSnapshot,longFrameSnapshot;
    private volatile boolean foreground;
    private final Choreographer.FrameCallback frame=new Choreographer.FrameCallback(){public void doFrame(long time){
        if(!running.get()||!foreground)return;
        if(lastFrame!=0){frames++;if(time-lastFrame>frameBudgetNanos*3/2)longFrames++;}
        lastFrame=time;frameSnapshot=frames;longFrameSnapshot=longFrames;
        Choreographer.getInstance().postFrameCallback(this);
    }};
    private long frameBudgetNanos=16_666_667L;
    @Override public void onCreate(Bundle state){super.onCreate(state);worker.setRemoveOnCancelPolicy(true);worker.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        setTitle(R.string.diagnostics_title);
        LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);int pad=(int)(20*getResources().getDisplayMetrics().density);content.setPadding(pad,pad,pad,pad);
        TextView explanation=new TextView(this);explanation.setText(R.string.diagnostics_explanation);content.addView(explanation);
        start=button(content,R.string.diagnostics_start);stop=button(content,R.string.diagnostics_stop);export=button(content,R.string.diagnostics_export);stop.setEnabled(false);export.setEnabled(false);
        summary=new TextView(this);summary.setTextIsSelectable(true);content.addView(summary);ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.addView(content);setContentView(scroll);
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(scroll,(v,insets)->{androidx.core.graphics.Insets i=insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()|androidx.core.view.WindowInsetsCompat.Type.ime());v.setPadding(i.left,i.top,i.right,i.bottom);return insets;});SprigNavigation.attach(this,SprigNavigation.SETTINGS);
        start.setOnClickListener(v->begin());stop.setOnClickListener(v->finishMeasurement());export.setOnClickListener(v->{Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"Sprig-diagnostics.json");startActivityForResult(intent,EXPORT);});
    }
    private MaterialButton button(LinearLayout p,int label){MaterialButton b=new MaterialButton(this);b.setText(label);b.setMinHeight((int)(48*getResources().getDisplayMetrics().density));p.addView(b);return b;}
    private void begin(){if(!running.compareAndSet(false,true))return;finishing.set(false);report=null;start.setEnabled(false);stop.setEnabled(true);export.setEnabled(false);frames=longFrames=frameSnapshot=longFrameSnapshot=0;lastFrame=0;
        float hz=getWindowManager().getDefaultDisplay().getRefreshRate();frameBudgetNanos=(long)(1_000_000_000d/Math.max(30,Math.min(240,hz)));Choreographer.getInstance().postFrameCallback(frame);
        worker.execute(()->{samples=new JSONArray();began=SystemClock.elapsedRealtime();cpuBegan=android.os.Process.getElapsedCpuTime();sample();if(running.get())sampling=worker.scheduleWithFixedDelay(this::sample,2,2,TimeUnit.SECONDS);});
    }
    private void sample(){if(!running.get())return;try{
        Runtime runtime=Runtime.getRuntime();Debug.MemoryInfo mem=new Debug.MemoryInfo();Debug.getMemoryInfo(mem);com.ccs.sprig.core.memory.MemoryBudget.Snapshot budget=SprigApp.get().getMemoryBudget().snapshot();
        JSONObject s=new JSONObject();s.put("elapsedMillis",SystemClock.elapsedRealtime()-began);s.put("cpuMillis",android.os.Process.getElapsedCpuTime()-cpuBegan);s.put("heapUsedBytes",runtime.totalMemory()-runtime.freeMemory());s.put("heapLimitBytes",runtime.maxMemory());s.put("pssKiB",mem.getTotalPss());s.put("threads",count("/proc/self/task"));s.put("fileDescriptors",count("/proc/self/fd"));s.put("retainedBudgetBytes",budget.limitBytes);s.put("retainedUsedBytes",budget.usedBytes);s.put("retainedPeakBytes",budget.peakBytes);s.put("rejectedReservations",budget.rejectedReservations);s.put("vpnRunning",CaptureVpnService.isRunning());s.put("vpnBytesUp",CaptureVpnService.bytesUp());s.put("vpnBytesDown",CaptureVpnService.bytesDown());s.put("observedFrameIntervals",frameSnapshot);s.put("longFrameIntervals",longFrameSnapshot);
        Intent battery=registerReceiver(null,new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));if(battery!=null){s.put("plugged",battery.getIntExtra(BatteryManager.EXTRA_PLUGGED,0)!=0);s.put("batteryLevel",battery.getIntExtra(BatteryManager.EXTRA_LEVEL,-1));s.put("batteryScale",battery.getIntExtra(BatteryManager.EXTRA_SCALE,-1));s.put("temperatureTenthsC",battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,-1));}samples.put(s);
        String display=s.toString(2);runOnUiThread(()->{if(!isFinishing())summary.setText(display);});
        if(samples.length()>=MAX_SAMPLES||SystemClock.elapsedRealtime()-began>=60000)complete();
    }catch(Exception error){fail(error);}}
    private static int count(String path){String[] items=new File(path).list();return items==null?-1:items.length;}
    private void finishMeasurement(){if(!running.get()||!finishing.compareAndSet(false,true))return;stop.setEnabled(false);worker.execute(this::complete);}
    private void complete(){if(!running.getAndSet(false))return;if(sampling!=null)sampling.cancel(false);try{JSONObject result=new JSONObject();result.put("schemaVersion",1);result.put("kind","explicit local resource samples");result.put("durationMillis",SystemClock.elapsedRealtime()-began);result.put("sampleIntervalMillis",2000);result.put("stoppedEarly",samples.length()<MAX_SAMPLES);result.put("frameBudgetNanos",frameBudgetNanos);result.put("limitations","Frame intervals measure this diagnostics window only, not every workspace or GPU rendering. Battery level while plugged in is not energy consumption. No universal speed or leak threshold is asserted.");result.put("samples",samples);report=result.toString(2);runOnUiThread(()->{Choreographer.getInstance().removeFrameCallback(frame);start.setEnabled(true);stop.setEnabled(false);export.setEnabled(true);});}catch(Exception error){fail(error);}}
    private void fail(Exception error){running.set(false);if(sampling!=null)sampling.cancel(false);runOnUiThread(()->{if(!isFinishing()){summary.setText(getString(R.string.diagnostics_failed,error.getClass().getSimpleName()));start.setEnabled(true);stop.setEnabled(false);}});}
    @Override protected void onStart(){super.onStart();foreground=true;}
    @Override protected void onStop(){foreground=false;Choreographer.getInstance().removeFrameCallback(frame);finishMeasurement();super.onStop();}
    @Override protected void onDestroy(){worker.shutdownNow();super.onDestroy();}
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);if(request==EXPORT&&result==Activity.RESULT_OK&&data!=null&&data.getData()!=null&&report!=null){String snapshot=report;export.setEnabled(false);android.net.Uri uri=data.getData();worker.execute(()->{try(java.io.OutputStream out=getContentResolver().openOutputStream(uri,"wt")){if(out==null)throw new java.io.IOException("No output stream");out.write(snapshot.getBytes(StandardCharsets.UTF_8));runOnUiThread(()->android.widget.Toast.makeText(this,R.string.diagnostics_exported,android.widget.Toast.LENGTH_SHORT).show());}catch(Exception error){runOnUiThread(()->summary.setText(getString(R.string.diagnostics_failed,error.getClass().getSimpleName())));}finally{runOnUiThread(()->{if(!isDestroyed())export.setEnabled(true);});}});}}
}
