package com.ccs.sprig.ui;

import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.projects.ProjectRepository;
import java.io.File;
import javax.crypto.KeyGenerator;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import com.google.android.material.textfield.TextInputEditText;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,application=SprigApp.class)
public class ProjectsActivityTest {
    private static ProjectRepository repository;
    public static class TestActivity extends ProjectsActivity {
        Model testModel;
        @Override protected Model createModel(){testModel=new Model(getApplication(),repository);return testModel;}
    }
    @Test public void explicitSaveOpenAndDeleteNeverStartsTraffic()throws Exception{
        File dir=java.nio.file.Files.createTempDirectory("sprig-project-ui").toFile();KeyGenerator generator=KeyGenerator.getInstance("AES");generator.init(256);javax.crypto.SecretKey key=generator.generateKey();repository=new ProjectRepository(dir,()->key);
        SprigApp app=SprigApp.get();app.getStore().clear();Exchange e=new Exchange();e.method="GET";e.url="http://fixture.invalid/";app.getStore().record(e);
        try(ActivityController<TestActivity> controller=Robolectric.buildActivity(TestActivity.class).setup()){
            TestActivity activity=controller.get();waitIdle(activity);
            java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
            activity.testModel.run(()->release.await(3,java.util.concurrent.TimeUnit.SECONDS),0);
            activity.getOnBackPressedDispatcher().onBackPressed();assertFalse("Opening previous workspace must wait for atomic project operation",activity.isFinishing());release.countDown();waitIdle(activity);
            View save=findText(activity.getWindow().getDecorView(),activity.getString(R.string.projects_new));assertNotNull(save);save.performClick();Shadows.shadowOf(Looper.getMainLooper()).idle();
            AlertDialog name=(AlertDialog)ShadowDialog.getLatestDialog();find(name.getWindow().getDecorView(),TextInputEditText.class).setText("Saved fixture");name.getButton(AlertDialog.BUTTON_POSITIVE).performClick();waitIdle(activity);assertEquals("Save error: "+activity.testModel.error,1,repository.list().size());
            app.getStore().clear();View row=findText(activity.getWindow().getDecorView(),"Saved fixture");assertNotNull(row);row.performClick();AlertDialog actions=(AlertDialog)ShadowDialog.getLatestDialog();actions.getListView().performItemClick(actions.getListView().getChildAt(0),0,0);
            AlertDialog confirm=(AlertDialog)ShadowDialog.getLatestDialog();confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();waitIdle(activity);assertEquals(1,app.getStore().size());assertEquals("http://fixture.invalid/",app.getStore().snapshot().get(0).url);assertFalse(com.ccs.sprig.vpn.CaptureVpnService.isRunning());
            row=findText(activity.getWindow().getDecorView(),"Saved fixture");row.performClick();actions=(AlertDialog)ShadowDialog.getLatestDialog();actions.getListView().performItemClick(actions.getListView().getChildAt(4),4,4);confirm=(AlertDialog)ShadowDialog.getLatestDialog();confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();waitIdle(activity);assertTrue(repository.list().isEmpty());activity.testModel.work.shutdownNow();
        }finally{app.getStore().clear();repository=null;for(File file:dir.listFiles())file.delete();dir.delete();}
    }
    private static void waitIdle(TestActivity activity)throws Exception{for(int i=0;i<300;i++){Shadows.shadowOf(Looper.getMainLooper()).idle();if(!activity.testModel.busy){Shadows.shadowOf(Looper.getMainLooper()).idle();return;}Thread.sleep(10);}fail("Project worker did not finish");}
    private static View findText(View view,String value){if(view instanceof TextView&&((TextView)view).getText().toString().startsWith(value))return view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){View found=findText(((ViewGroup)view).getChildAt(i),value);if(found!=null)return found;}return null;}
    private static <T extends View>T find(View view,Class<T> type){if(type.isInstance(view))return type.cast(view);if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){T found=find(((ViewGroup)view).getChildAt(i),type);if(found!=null)return found;}return null;}
}
