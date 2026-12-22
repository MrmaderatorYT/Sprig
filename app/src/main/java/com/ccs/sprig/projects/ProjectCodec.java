package com.ccs.sprig.projects;

import com.ccs.sprig.core.model.Exchange;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Versioned, allocation-bounded binary format inside authenticated encryption. */
public final class ProjectCodec {
    public static final int MAX_BYTES=4*1024*1024, MAX_ENTRIES=1000, MAX_DRAFTS=8;
    private static final int MAGIC=0x5350524a, VERSION=1, MAX_TEXT=1024*1024;
    private ProjectCodec(){}
    public static byte[] encode(ProjectSnapshot project)throws IOException{
        validate(project);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(new FilterOutputStream(bytes){
            int count;
            @Override public void write(int value)throws IOException{reserve(1);this.out.write(value);}
            @Override public void write(byte[] b,int offset,int length)throws IOException{reserve(length);this.out.write(b,offset,length);}
            void reserve(int n)throws IOException{if(n<0||count>MAX_BYTES-n)throw new IOException("Project exceeds 4 MiB; clear some history or save a smaller session");count+=n;}
        })){
            out.writeInt(MAGIC);out.writeInt(VERSION);text(out,project.id);text(out,project.name);out.writeBoolean(project.archived);out.writeLong(project.updatedAt);
            out.writeInt(project.drafts.size());for(ProjectSnapshot.Draft d:project.drafts){text(out,d.name,320);text(out,d.url,16*1024);text(out,d.raw,MAX_TEXT);text(out,d.protocol,32);}
            out.writeInt(project.exchanges.size());for(Exchange e:project.exchanges){
                out.writeLong(e.timeMillis);out.writeLong(e.durationMillis);text(out,e.method,256);text(out,e.url,16*1024);text(out,e.protocol,32);text(out,e.upstreamProtocol,32);out.writeInt(e.status);
                text(out,e.requestHeaders,128*1024);text(out,e.responseHeaders,128*1024);text(out,e.error,16*1024);data(out,e.requestBody,512*1024);data(out,e.responseBody,512*1024);out.writeBoolean(e.tls);out.writeBoolean(e.truncated);
            }
        }
        return bytes.toByteArray();
    }
    public static ProjectSnapshot decode(byte[] bytes)throws IOException{
        if(bytes.length>MAX_BYTES)throw new IOException("Project exceeds size limit");
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(bytes))){
            if(in.readInt()!=MAGIC)throw new IOException("Invalid project");
            if(in.readInt()!=VERSION)throw new IOException("Unsupported project schema; original file was not changed");
            String id=text(in,128),name=text(in,320);boolean archived=in.readBoolean();long time=in.readLong();
            List<ProjectSnapshot.Draft> drafts=new ArrayList<>();int nd=count(in,MAX_DRAFTS);for(int i=0;i<nd;i++)drafts.add(new ProjectSnapshot.Draft(text(in,320),text(in,16*1024),text(in,MAX_TEXT),text(in,32)));
            List<Exchange> entries=new ArrayList<>();int ne=count(in,MAX_ENTRIES);for(int i=0;i<ne;i++){
                Exchange e=new Exchange();e.timeMillis=in.readLong();e.durationMillis=in.readLong();e.method=text(in,256);e.url=text(in,16*1024);e.protocol=text(in,32);e.upstreamProtocol=text(in,32);e.status=in.readInt();
                e.requestHeaders=text(in,128*1024);e.responseHeaders=text(in,128*1024);e.error=text(in,16*1024);e.requestBody=data(in,512*1024);e.responseBody=data(in,512*1024);e.tls=in.readBoolean();e.truncated=in.readBoolean();entries.add(e);
            }
            if(in.read()!=-1)throw new IOException("Trailing project data");
            ProjectSnapshot result=new ProjectSnapshot(id,name,archived,time,entries,drafts);validate(result);return result;
        }catch(IllegalArgumentException e){throw new IOException("Invalid project",e);}
    }
    /** One exchange in the project format, for the live journal; bodies over 512 KiB are cut and marked truncated. */
    public static byte[] encodeExchange(Exchange e)throws IOException{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(bytes)){
            byte[] request=cut(e.requestBody),response=cut(e.responseBody);boolean truncated=e.truncated||request!=e.requestBody&&e.requestBody!=null||response!=e.responseBody&&e.responseBody!=null;
            out.writeInt(MAGIC+1);out.writeLong(e.id);out.writeLong(e.timeMillis);out.writeLong(e.durationMillis);text(out,limit(e.method,256),256);text(out,limit(e.url,16*1024),16*1024);text(out,limit(e.protocol,32),32);text(out,limit(e.upstreamProtocol,32),32);out.writeInt(e.status);
            text(out,limit(e.requestHeaders,128*1024),128*1024);text(out,limit(e.responseHeaders,128*1024),128*1024);text(out,limit(e.error,16*1024),16*1024);data(out,request,512*1024);data(out,response,512*1024);out.writeBoolean(e.tls);out.writeBoolean(truncated);
        }
        return bytes.toByteArray();
    }
    public static Exchange decodeExchange(byte[] bytes)throws IOException{
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(bytes))){
            if(in.readInt()!=MAGIC+1)throw new IOException("Invalid journal record");
            Exchange e=new Exchange();e.id=in.readLong();e.timeMillis=in.readLong();e.durationMillis=in.readLong();e.method=text(in,256);e.url=text(in,16*1024);e.protocol=text(in,32);e.upstreamProtocol=text(in,32);e.status=in.readInt();
            e.requestHeaders=text(in,128*1024);e.responseHeaders=text(in,128*1024);e.error=text(in,16*1024);e.requestBody=data(in,512*1024);e.responseBody=data(in,512*1024);e.tls=in.readBoolean();e.truncated=in.readBoolean();
            if(in.read()!=-1)throw new IOException("Trailing journal data");
            return e;
        }
    }
    private static byte[] cut(byte[] body){if(body==null)return new byte[0];return body.length>512*1024?Arrays.copyOf(body,512*1024):body;}
    /** Cuts by UTF-8 safety margin: a Java char encodes to at most 3 bytes, and limits are on encoded bytes. */
    private static String limit(String value,int maxBytes){if(value==null)return "";if(value.length()*3<=maxBytes)return value;byte[] b=value.getBytes(StandardCharsets.UTF_8);if(b.length<=maxBytes)return value;String cut=new String(b,0,maxBytes,StandardCharsets.UTF_8);while(cut.getBytes(StandardCharsets.UTF_8).length>maxBytes)cut=cut.substring(0,cut.length()-1);return cut;}
    private static int count(DataInputStream in,int max)throws IOException{int n=in.readInt();if(n<0||n>max)throw new IOException("Project count exceeds limit");return n;}
    private static void validate(ProjectSnapshot p)throws IOException{
        if(p==null||p.id==null||!p.id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")||p.name==null||p.name.trim().isEmpty()||p.name.length()>80||p.exchanges.size()>MAX_ENTRIES||p.drafts.size()>MAX_DRAFTS)throw new IOException("Invalid project metadata or count");
    }
    private static void text(DataOutputStream out,String value)throws IOException{text(out,value,MAX_TEXT);}
    private static void text(DataOutputStream out,String value,int max)throws IOException{
        if(value==null)value="";if(value.length()>max)throw new IOException("Project text exceeds limit");data(out,value.getBytes(StandardCharsets.UTF_8),max);
    }
    private static String text(DataInputStream in,int max)throws IOException{return new String(data(in,max),StandardCharsets.UTF_8);}
    private static void data(DataOutputStream out,byte[] value,int max)throws IOException{if(value==null)value=new byte[0];if(value.length>max)throw new IOException("Project field exceeds limit");out.writeInt(value.length);out.write(value);}
    private static byte[] data(DataInputStream in,int max)throws IOException{int n=in.readInt();if(n<0||n>max||n>in.available())throw new IOException("Project field length exceeds limit");byte[] value=new byte[n];in.readFully(value);return value;}
}
