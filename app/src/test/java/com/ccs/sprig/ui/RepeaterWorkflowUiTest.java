package com.ccs.sprig.ui;

import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.os.Bundle;
import com.ccs.sprig.SprigApp;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,application=SprigApp.class)
public class RepeaterWorkflowUiTest {
    @Test public void newTabAndBookmarkSurviveRecreationWithoutBundleBodies(){
        RepeaterWorkspace.INSTANCE.clear();
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
            View root=c.get().getWindow().getDecorView();BottomNavigationView nav=find(root,BottomNavigationView.class);nav.setSelectedItemId(103);
            TextView add=text(root,"New");assertNotNull(add);add.performClick();assertEquals(2,RepeaterWorkspace.INSTANCE.tabs().size());
            RepeaterWorkspace.INSTANCE.bookmark(RepeaterWorkspace.INSTANCE.current().id);
            long id=RepeaterWorkspace.INSTANCE.current().id;c.saveInstanceState(new Bundle());c.recreate();assertEquals(id,RepeaterWorkspace.INSTANCE.current().id);assertTrue(RepeaterWorkspace.INSTANCE.current().bookmarked);
            assertNotNull(text(c.get().getWindow().getDecorView(),"Import cURL / HAR"));
        }finally{RepeaterWorkspace.INSTANCE.clear();}
    }
    @Test public void openingEmptyProjectDiscardsPreviousCredentialsWithoutSending()throws Exception{
        RepeaterWorkspace.INSTANCE.clear();
        try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
            MainActivity a=c.get();BottomNavigationView nav=find(a.getWindow().getDecorView(),BottomNavigationView.class);nav.setSelectedItemId(103);
            java.lang.reflect.Field url=MainActivity.class.getDeclaredField("urlEditor"),raw=MainActivity.class.getDeclaredField("requestEditor");url.setAccessible(true);raw.setAccessible(true);
            ((android.widget.EditText)url.get(a)).setText("https://private.fixture/");((android.widget.EditText)raw.get(a)).setText("GET /secret HTTP/1.1\r\nHost: private.fixture\r\nCookie: secret-session\r\n\r\n");
            c.pause().stop();assertTrue(RepeaterWorkspace.INSTANCE.current().raw.contains("secret-session"));MainActivity.restoreProjectDrafts(java.util.Collections.emptyList());c.start().resume().visible();
            RepeaterWorkspace.Tab restored=RepeaterWorkspace.INSTANCE.current();assertNotNull(restored);assertEquals("https://example.com/",restored.url);assertFalse(restored.raw.contains("secret"));assertEquals("AUTO",restored.protocol);assertFalse(com.ccs.sprig.vpn.CaptureVpnService.isRunning());
        }finally{RepeaterWorkspace.INSTANCE.clear();}
    }
    private static TextView text(View v,String wanted){if(v instanceof TextView&&wanted.contentEquals(((TextView)v).getText()))return (TextView)v;if(v instanceof ViewGroup)for(int i=0;i<((ViewGroup)v).getChildCount();i++){TextView r=text(((ViewGroup)v).getChildAt(i),wanted);if(r!=null)return r;}return null;}
    private static <T>T find(View v,Class<T> cls){if(cls.isInstance(v))return cls.cast(v);if(v instanceof ViewGroup)for(int i=0;i<((ViewGroup)v).getChildCount();i++){T r=find(((ViewGroup)v).getChildAt(i),cls);if(r!=null)return r;}return null;}
}
