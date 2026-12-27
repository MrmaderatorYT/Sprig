package com.ccs.sprig.vpn;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Intent;
import org.robolectric.RuntimeEnvironment;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.net.LatestTaskExecutor;
import java.lang.reflect.Field;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/**
 * A crash during capture left a foreground record with no process and a "capture active" notification on a device.
 * A new process stops such a record, and never a service object that exists in this process.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,application=SprigApp.class)
public class StaleForegroundRecordTest {
    private static final int CAPTURE_NOTIFICATION=11;
    private Application app;

    @Before public void setup(){app=RuntimeEnvironment.getApplication();}

    private void post(String tag,int id){
        Notification notice=new Notification.Builder(app,"capture").setSmallIcon(R.drawable.ic_shield).setContentTitle("capture").build();
        app.getSystemService(NotificationManager.class).notify(tag,id,notice);
    }
    private Intent nextStopped(){return Shadows.shadowOf(app).getNextStoppedService();}

    @Test public void captureNotificationWithoutServiceObjectStopsTheStaleRecord(){
        post(null,CAPTURE_NOTIFICATION);
        assertTrue(CaptureVpnService.clearStaleForeground(app));
        Intent stopped=nextStopped();
        assertNotNull("The stale record must be stopped",stopped);
        assertEquals(CaptureVpnService.class.getName(),stopped.getComponent().getClassName());
    }
    @Test public void withoutCaptureNotificationNothingIsStopped(){
        assertFalse(CaptureVpnService.clearStaleForeground(app));
        assertNull(nextStopped());
    }
    @Test public void otherNotificationsDoNotCount(){
        post(null,CAPTURE_NOTIFICATION+1);
        post("other",CAPTURE_NOTIFICATION);
        assertFalse(CaptureVpnService.clearStaleForeground(app));
        assertNull(nextStopped());
    }
    @Test public void serviceObjectOfThisProcessIsNeverStopped()throws Exception{
        ServiceController<CaptureVpnService> controller=Robolectric.buildService(CaptureVpnService.class).create();
        try{
            post(null,CAPTURE_NOTIFICATION);
            assertFalse(CaptureVpnService.clearStaleForeground(app));
            assertNull(nextStopped());
        }finally{
            controller.destroy();
            Field field=CaptureVpnService.class.getDeclaredField("lifecycle");field.setAccessible(true);
            assertTrue(((LatestTaskExecutor)field.get(controller.get())).awaitTermination(5,TimeUnit.SECONDS));
        }
        // After onDestroy the same notification can only be stale.
        assertTrue(CaptureVpnService.clearStaleForeground(app));
        assertNotNull(nextStopped());
    }
}
