package com.ccs.sprig.ui;

import com.ccs.sprig.SprigApp;
import java.lang.reflect.Field;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.Shadows;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,application=SprigApp.class)
public class DiagnosticsActivityTest {
    @Test public void stopProducesBoundedReportWithoutTrafficAndLeavingStopsMeasurement()throws Exception{
        org.robolectric.android.controller.ActivityController<DiagnosticsActivity> c=Robolectric.buildActivity(DiagnosticsActivity.class).setup();DiagnosticsActivity a=c.get();
        try{
            java.lang.reflect.Method begin=DiagnosticsActivity.class.getDeclaredMethod("begin");begin.setAccessible(true);begin.invoke(a);
            Field samples=field("samples");long until=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
            while(samples.get(a)==null&&System.nanoTime()<until)Thread.sleep(10);
            assertNotNull(samples.get(a));c.pause().stop();
            Field report=field("report");while(report.get(a)==null&&System.nanoTime()<until)Thread.sleep(10);
            assertNotNull(report.get(a));JSONObject result=new JSONObject((String)report.get(a));assertEquals(1,result.getInt("schemaVersion"));
            assertTrue(result.getJSONArray("samples").length()<=31);assertTrue(result.getBoolean("stoppedEarly"));assertFalse(result.toString().contains("requestBody"));assertFalse(result.toString().contains("selected_apps"));
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        }finally{c.destroy();}
    }
    private static Field field(String name)throws Exception{Field f=DiagnosticsActivity.class.getDeclaredField(name);f.setAccessible(true);return f;}
}
