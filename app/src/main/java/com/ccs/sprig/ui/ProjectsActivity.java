package com.ccs.sprig.ui;

import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.projects.*;
import com.ccs.sprig.vpn.CaptureVpnService;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import java.io.File;
import java.util.*;
import java.util.concurrent.ExecutorService;

/** Explicit local project operations; no file work or cryptography runs on the UI thread. */
public class ProjectsActivity extends AppCompatActivity {
    private static final int BG=0xff101411,TEXT=0xffe1e8df,MUTED=0xffa9b7ad;
    private Model model;
    private final Handler main=new Handler(Looper.getMainLooper());
    private Adapter adapter;
    private TextView status;
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);WindowCompat.setDecorFitsSystemWindows(getWindow(),false);
        model=createModel();
        getOnBackPressedDispatcher().addCallback(this,new androidx.activity.OnBackPressedCallback(true){
            @Override public void handleOnBackPressed(){if(model.busy)Toast.makeText(ProjectsActivity.this,R.string.projects_busy,Toast.LENGTH_SHORT).show();else finish();}
        });
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(BG);root.setPadding(dp(16),0,dp(16),0);
        ViewCompat.setOnApplyWindowInsetsListener(root,(v,insets)->{Insets bars=insets.getInsets(WindowInsetsCompat.Type.systemBars()|WindowInsetsCompat.Type.ime());v.setPadding(bars.left+dp(16),bars.top,bars.right+dp(16),bars.bottom);return insets;});
        MaterialButton back=button("‹ "+getString(R.string.projects_title));back.setOnClickListener(v->finish());root.addView(back);
        TextView intro=text(getString(R.string.projects_intro),14);root.addView(intro);
        root.addView(text(getString(R.string.projects_quota),12));
        MaterialButton create=button(getString(R.string.projects_new));create.setOnClickListener(v->name(null));root.addView(create);
        status=text("",12);root.addView(status);
        RecyclerView list=new RecyclerView(this);list.setLayoutManager(new LinearLayoutManager(this));adapter=new Adapter();list.setAdapter(adapter);root.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
    }
    protected Model createModel(){return new ViewModelProvider(this).get(Model.class);}
    @Override protected void onStart(){super.onStart();model.observer=()->main.post(()->{if(!isDestroyed()&&!isFinishing())render();});render();model.refresh();}
    @Override protected void onStop(){model.observer=null;super.onStop();}
    @Override protected void onDestroy(){main.removeCallbacksAndMessages(null);super.onDestroy();}
    private void render(){adapter.rows=model.rows;adapter.notifyDataSetChanged();status.setText(model.busy?getString(R.string.projects_busy):model.rows.isEmpty()?getString(R.string.projects_empty):"");if(model.error!=null){String error=model.error;model.error=null;new MaterialAlertDialogBuilder(this).setTitle(R.string.projects_error).setMessage(error).setPositiveButton(android.R.string.ok,null).show();}if(model.message!=0){Toast.makeText(this,model.message,Toast.LENGTH_LONG).show();model.message=0;}if(model.journalStats!=null&&!model.busy){com.ccs.sprig.projects.ProjectJournal.Stats stats=model.journalStats;model.journalStats=null;showJournal(model.journalId,model.journalName,stats);}}
    private void name(ProjectRepository.Info row){
        TextInputLayout box=new TextInputLayout(this);box.setHint(getString(R.string.projects_name));TextInputEditText input=new TextInputEditText(this);input.setSingleLine(true);input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(80)});box.addView(input);if(row!=null)input.setText(row.name);
        androidx.appcompat.app.AlertDialog dialog=new MaterialAlertDialogBuilder(this).setTitle(row==null?R.string.projects_new:R.string.projects_rename).setView(box).setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok,null).create();
        dialog.setOnShowListener(v->dialog.getButton(-1).setOnClickListener(w->{String value=input.getText().toString().trim();if(value.isEmpty()){box.setError(getString(R.string.projects_name_error));return;}dialog.dismiss();if(row==null){List<ProjectSnapshot.Draft> drafts=MainActivity.snapshotProjectDrafts();model.run(()->model.repository.create(value,SprigApp.get().getStore().snapshot(),drafts),R.string.projects_saved);}else model.run(()->model.repository.rename(row.id,value),R.string.projects_saved);}));dialog.show();
    }
    private void actions(ProjectRepository.Info row){
        if(!row.readable){new MaterialAlertDialogBuilder(this).setTitle(R.string.projects_unreadable).setMessage(R.string.projects_unreadable_detail).setNegativeButton(android.R.string.cancel,null).setPositiveButton(R.string.projects_delete,(d,w)->confirm(R.string.projects_confirm_delete,()->model.run(()->model.repository.delete(row.id),0))).show();return;}

        com.ccs.sprig.projects.ProjectJournal.Writer recording=SprigApp.get().activeJournal();boolean here=recording!=null&&recording.projectId().equals(row.id);
        String[] labels={getString(R.string.projects_open),getString(R.string.projects_overwrite),getString(R.string.projects_rename),getString(row.archived?R.string.projects_unarchive:R.string.projects_archive),getString(R.string.projects_delete),getString(here?R.string.journal_stop:R.string.journal_record),getString(R.string.journal_browse)};
        new MaterialAlertDialogBuilder(this).setTitle(row.name).setItems(labels,(d,which)->{
            if(which==5){if(here)model.stopJournal();else confirm(R.string.journal_confirm_record,()->model.startJournal(row.id));return;}
            if(which==6){model.journalStats(row.id,row.name);return;}
            if(which==0){if(CaptureVpnService.isRunning()){Toast.makeText(this,R.string.projects_stop_first,Toast.LENGTH_LONG).show();return;}confirm(R.string.projects_confirm_open,()->model.open(row.id));}
            else if(which==1)confirm(R.string.projects_confirm_overwrite,()->{List<ProjectSnapshot.Draft> drafts=MainActivity.snapshotProjectDrafts();model.run(()->model.repository.save(new ProjectSnapshot(row.id,row.name,row.archived,System.currentTimeMillis(),SprigApp.get().getStore().snapshot(),drafts)),R.string.projects_saved);});
            else if(which==2)name(row);
            else if(which==3)model.run(()->model.repository.archive(row.id,!row.archived),0);
            else confirm(R.string.projects_confirm_delete,()->model.run(()->model.repository.delete(row.id),0));
        }).show();
    }
    private void showJournal(String id,String name,com.ccs.sprig.projects.ProjectJournal.Stats stats){
        String text=getString(R.string.journal_stats,stats.records,stats.segments,android.text.format.Formatter.formatShortFileSize(this,stats.bytes))+(stats.interruptedRecords>0?"\n"+getString(R.string.journal_interrupted):"");
        com.ccs.sprig.projects.ProjectJournal.Writer recording=SprigApp.get().activeJournal();
        if(recording!=null&&recording.projectId().equals(id))text+="\n\n"+getString(R.string.journal_recording,recording.written(),recording.dropped())+(recording.error()==null?"":"\n"+recording.error());
        int pages=(stats.records+com.ccs.sprig.projects.ProjectJournal.PAGE-1)/com.ccs.sprig.projects.ProjectJournal.PAGE;
        MaterialAlertDialogBuilder builder=new MaterialAlertDialogBuilder(this).setTitle(name).setMessage(text).setPositiveButton(R.string.common_close,null);
        if(pages>0)builder.setNeutralButton(R.string.journal_load_page,(d,w)->choosePage(id,pages));
        builder.show();
    }
    private void choosePage(String id,int pages){
        int shown=Math.min(pages,500);String[] labels=new String[shown];int size=com.ccs.sprig.projects.ProjectJournal.PAGE;
        for(int i=0;i<shown;i++){int page=pages-1-i;labels[i]=getString(R.string.journal_page,page*size+1,(page+1)*size);}
        new MaterialAlertDialogBuilder(this).setTitle(R.string.journal_load_page).setItems(labels,(d,which)->{
            if(CaptureVpnService.isRunning()){Toast.makeText(this,R.string.projects_stop_first,Toast.LENGTH_LONG).show();return;}
            int page=pages-1-which;confirm(R.string.journal_confirm_load,()->model.loadPage(id,page*size));
        }).setNegativeButton(R.string.common_cancel,null).show();
    }
    private void confirm(int message,Runnable action){new MaterialAlertDialogBuilder(this).setMessage(message).setNegativeButton(android.R.string.cancel,null).setPositiveButton(android.R.string.ok,(d,w)->action.run()).show();}
    private MaterialButton button(String value){MaterialButton b=new MaterialButton(this);b.setText(value);return b;}
    private TextView text(String value,int size){TextView t=new TextView(this);t.setText(value);t.setTextColor(size>12?TEXT:MUTED);t.setTextSize(size);t.setPadding(dp(6),dp(8),dp(6),dp(8));return t;}
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private final class Adapter extends RecyclerView.Adapter<Holder>{
        List<ProjectRepository.Info> rows=Collections.emptyList();
        @Override public Holder onCreateViewHolder(ViewGroup parent,int type){TextView t=text("",16);t.setMinHeight(dp(76));t.setGravity(Gravity.CENTER_VERTICAL);t.setBackgroundResource(android.R.drawable.list_selector_background);return new Holder(t);}
        @Override public void onBindViewHolder(Holder h,int position){ProjectRepository.Info p=rows.get(position);h.text.setText(p.readable?(p.archived?getString(R.string.projects_archived):"")+p.name+"\n"+getString(R.string.projects_counts,p.exchanges,p.drafts):getString(R.string.projects_unreadable)+"\n"+p.id);h.text.setOnClickListener(v->actions(p));}
        @Override public int getItemCount(){return rows.size();}
    }
    private static final class Holder extends RecyclerView.ViewHolder{final TextView text;Holder(TextView text){super(text);this.text=text;}}
    public static final class Model extends AndroidViewModel {
        final ProjectRepository repository;
        final ExecutorService work=UiWorkQueue.create("sprig-projects",1);
        final Handler main=new Handler(Looper.getMainLooper());
        volatile List<ProjectRepository.Info> rows=Collections.emptyList();volatile boolean busy;volatile String error;volatile int message;volatile Runnable observer;
        public Model(Application app){this(app,new ProjectRepository(new File(app.getNoBackupFilesDir(),"projects"),new AndroidProjectKey()));}
        public Model(Application app,ProjectRepository repository){super(app);this.repository=repository;}
        interface Task{void perform()throws Exception;}
        void refresh(){if(!busy)run(()->{},0);}
        void open(String id){run(()->{ProjectSnapshot p=repository.load(id);if(CaptureVpnService.isRunning())throw new java.io.IOException(getApplication().getString(R.string.projects_stop_first));RepeaterWorkspace checked=new RepeaterWorkspace();for(ProjectSnapshot.Draft draft:p.drafts)checked.add(draft.name,draft.url,draft.raw,draft.protocol);SprigApp.get().getStore().replaceSnapshot(p.exchanges);MainActivity.restoreProjectDrafts(p.drafts);},R.string.projects_opened);}
        void run(Task task,int success){
            if(busy){message=R.string.projects_busy;notifyObserver();return;}busy=true;notifyObserver();
            UiWorkQueue.submit(work,()->{try{task.perform();rows=repository.list();message=success;}catch(Exception e){error=e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();}finally{busy=false;notifyObserver();}},()->{busy=false;message=R.string.projects_busy;notifyObserver();});
        }
        void notifyObserver(){Runnable r=observer;if(r!=null)r.run();}
        volatile String journalId,journalName;volatile com.ccs.sprig.projects.ProjectJournal.Stats journalStats;
        void startJournal(String id){run(()->{com.ccs.sprig.projects.ProjectJournal.Writer writer=repository.journal(id).openWriter();com.ccs.sprig.projects.ProjectJournal.Writer previous=SprigApp.get().startJournal(writer);if(previous!=null)previous.close();},R.string.journal_started);}
        void stopJournal(){run(()->{com.ccs.sprig.projects.ProjectJournal.Writer previous=SprigApp.get().stopJournal();if(previous!=null)previous.close();},R.string.journal_stopped);}
        void journalStats(String id,String name){run(()->{journalStats=repository.journal(id).stats();journalId=id;journalName=name;},0);}
        void loadPage(String id,int offset){run(()->{List<com.ccs.sprig.core.model.Exchange> page=repository.journal(id).page(offset,com.ccs.sprig.projects.ProjectJournal.PAGE);if(CaptureVpnService.isRunning())throw new java.io.IOException(getApplication().getString(R.string.projects_stop_first));List<com.ccs.sprig.core.model.Exchange> newestFirst=new ArrayList<>(page);Collections.reverse(newestFirst);SprigApp.get().getStore().replaceSnapshot(newestFirst);},R.string.journal_loaded);}
        @Override protected void onCleared(){observer=null;work.shutdownNow();main.removeCallbacksAndMessages(null);}
    }
}
