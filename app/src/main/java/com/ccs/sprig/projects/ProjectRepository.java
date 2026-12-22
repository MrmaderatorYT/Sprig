package com.ccs.sprig.projects;

import java.io.*;
import java.nio.file.*;
import java.security.GeneralSecurityException;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** Private, bounded, authenticated project files. Every public operation requires a worker thread. */
public final class ProjectRepository {
    public static final int MAX_PROJECTS=20;
    public static final long MAX_DISK_BYTES=32L*1024*1024;
    private static final byte[] AAD="Sprig project AES-GCM v1".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    private static final Object LOCK=new Object();
    private final File directory;
    private final KeySource keySource;
    public interface KeySource { javax.crypto.SecretKey key() throws GeneralSecurityException,IOException; }
    public ProjectRepository(File directory,KeySource keySource){this.directory=directory;this.keySource=keySource;}
    public static final class Info {
        public final String id,name;public final long updatedAt;public final boolean archived,readable;public final int exchanges,drafts;
        Info(ProjectSnapshot p){id=p.id;name=p.name;updatedAt=p.updatedAt;archived=p.archived;readable=true;exchanges=p.exchanges.size();drafts=p.drafts.size();}
        Info(String id){this.id=id;name="";updatedAt=0;archived=false;readable=false;exchanges=0;drafts=0;}
    }
    public List<Info> list()throws IOException{
        synchronized(LOCK){List<Info> projects=new ArrayList<>();for(File file:files()){
            String id=file.getName().substring(0,file.getName().length()-6);file(id); // Reject unknown names without deleting them.
            try{projects.add(new Info(read(file)));}catch(IOException unreadable){projects.add(new Info(id));}
        }projects.sort((a,b)->Long.compare(b.updatedAt,a.updatedAt));return projects;}
    }
    public ProjectSnapshot create(String name,List<com.ccs.sprig.core.model.Exchange> entries,List<ProjectSnapshot.Draft> drafts)throws IOException{
        synchronized(LOCK){ProjectSnapshot p=new ProjectSnapshot(UUID.randomUUID().toString(),name.trim(),false,System.currentTimeMillis(),entries,drafts);save(p);return p;}
    }
    public ProjectSnapshot load(String id)throws IOException{synchronized(LOCK){return read(file(id));}}
    public void save(ProjectSnapshot project)throws IOException{
        synchronized(LOCK){
            File target=file(project.id);File[] files=files();boolean exists=target.isFile();if(!exists&&files.length>=MAX_PROJECTS)throw new IOException("Project limit reached (20)");
            byte[] plain=ProjectCodec.encode(project),encrypted;
            try{
                Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,keySource.key());cipher.updateAAD(AAD);byte[] iv=cipher.getIV();if(iv.length!=12)throw new IOException("Unsupported encryption IV");
                byte[] payload=cipher.doFinal(plain);encrypted=new byte[4+iv.length+payload.length];encrypted[0]='S';encrypted[1]='P';encrypted[2]='E';encrypted[3]=1;System.arraycopy(iv,0,encrypted,4,iv.length);System.arraycopy(payload,0,encrypted,16,payload.length);
            }catch(GeneralSecurityException error){throw new IOException("Project encryption key is unavailable",error);}finally{Arrays.fill(plain,(byte)0);}
            long total=0;for(File f:files)total+=f.length();
            // Include temporary replacement bytes; retain the old file if quota or write fails.
            if(total>MAX_DISK_BYTES-encrypted.length)throw new IOException("Project disk quota reached (32 MiB)");
            if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("Cannot create project storage");
            File pending=new File(directory,project.id+".pending");
            try{
                try(FileOutputStream output=new FileOutputStream(pending)){output.write(encrypted);output.getFD().sync();}
                try{Files.move(pending.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
                catch(AtomicMoveNotSupportedException error){throw new IOException("Project storage does not support atomic replacement",error);}
            }finally{if(pending.exists()&&!pending.delete())pending.deleteOnExit();Arrays.fill(encrypted,(byte)0);}
        }
    }
    public void rename(String id,String name)throws IOException{synchronized(LOCK){ProjectSnapshot p=load(id);save(new ProjectSnapshot(id,name.trim(),p.archived,System.currentTimeMillis(),p.exchanges,p.drafts));}}
    public void archive(String id,boolean archived)throws IOException{synchronized(LOCK){ProjectSnapshot p=load(id);save(new ProjectSnapshot(id,p.name,archived,System.currentTimeMillis(),p.exchanges,p.drafts));}}
    public void delete(String id)throws IOException{synchronized(LOCK){File target=file(id);new ProjectJournal(directory,id,keySource).delete();if(target.exists()&&!target.delete())throw new IOException("Cannot delete project");}}
    /** The live history journal stored next to a project. */
    public ProjectJournal journal(String id)throws IOException{file(id);return new ProjectJournal(directory,id,keySource);}
    private File[] files()throws IOException{
        if(!directory.exists())return new File[0];File[] pending=directory.listFiles((dir,name)->name.endsWith(".pending"));
        if(pending==null)throw new IOException("Cannot inspect project storage");for(File f:pending){file(f.getName().substring(0,f.getName().length()-8));if(!f.delete())throw new IOException("Cannot remove interrupted project write");}
        File[] result=directory.listFiles((dir,name)->name.endsWith(".sprig"));
        if(result==null)throw new IOException("Cannot list projects");if(result.length>MAX_PROJECTS)throw new IOException("Project count exceeds limit");return result;
    }
    private File file(String id)throws IOException{if(id==null||!id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw new IOException("Invalid project ID");return new File(directory,id+".sprig");}
    private ProjectSnapshot read(File file)throws IOException{
        if(!file.isFile()||file.length()<32||file.length()>ProjectCodec.MAX_BYTES+32L)throw new IOException("Invalid project file size");
        byte[] encrypted;
        try(InputStream in=new FileInputStream(file);ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buffer=new byte[8192];int n;while((n=in.read(buffer))!=-1){if(out.size()>ProjectCodec.MAX_BYTES+32-n)throw new IOException("Project exceeds size limit");out.write(buffer,0,n);}encrypted=out.toByteArray();
        }
        if(encrypted.length<32||encrypted[0]!='S'||encrypted[1]!='P'||encrypted[2]!='E'||encrypted[3]!=1)throw new IOException("Unsupported project envelope");
        byte[] plain=null;
        try{
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,keySource.key(),new GCMParameterSpec(128,encrypted,4,12));cipher.updateAAD(AAD);
            // Authenticate before exposing any snapshot. No partially decrypted data is restored.
            plain=cipher.doFinal(encrypted,16,encrypted.length-16);ProjectSnapshot p=ProjectCodec.decode(plain);if(!file.getName().equals(p.id+".sprig"))throw new IOException("Project ID mismatch");return p;
        }catch(GeneralSecurityException error){throw new IOException("Project cannot be authenticated; the file was not changed",error);}
        finally{Arrays.fill(encrypted,(byte)0);if(plain!=null)Arrays.fill(plain,(byte)0);}
    }
}
