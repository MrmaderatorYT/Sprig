package com.ccs.sprig.ui;

import java.util.ArrayList;
import java.util.List;

/** Process-local tabs. No Bundle/Intent serialization, no implicit disk writes or network jobs. */
public final class RepeaterWorkspace {
    public static final int MAX_TABS=8, MAX_REVISIONS=8, MAX_TEXT=1024*1024;
    private static final long MAX_BYTES=12L*1024*1024;
    public static final RepeaterWorkspace INSTANCE=new RepeaterWorkspace();
    public static final class Revision {
        public final String url,raw,protocol;
        Revision(String url,String raw,String protocol){this.url=url;this.raw=raw;this.protocol=protocol;}
        long bytes(){return 2L*(url.length()+raw.length()+protocol.length());}
    }
    public static final class Tab {
        public final long id;public final String name,url,raw,protocol,response,meta;public final boolean bookmarked;public final List<Revision> revisions;
        Tab(Mutable t){id=t.id;name=t.name;url=t.url;raw=t.raw;protocol=t.protocol;response=t.response;meta=t.meta;bookmarked=t.bookmarked;revisions=List.copyOf(t.revisions);}
    }
    private static final class Mutable {
        long id;String name,url,raw,protocol,response="",meta="";boolean bookmarked;List<Revision> revisions=new ArrayList<>();
        long bytes(){long n=2L*(name.length()+url.length()+raw.length()+protocol.length()+response.length()+meta.length());for(Revision r:revisions)n+=r.bytes();return n;}
    }
    private final List<Mutable> tabs=new ArrayList<>();private long sequence;private long selected;
    public synchronized List<Tab> tabs(){List<Tab> out=new ArrayList<>();for(Mutable t:tabs)out.add(new Tab(t));return out;}
    public synchronized Tab current(){return selected==0?null:find(selected)==null?null:new Tab(find(selected));}
    public synchronized long add(String name,String url,String raw,String protocol){check(url,raw,protocol);if(tabs.size()>=MAX_TABS)throw new IllegalArgumentException("At most 8 Repeater tabs");Mutable t=new Mutable();t.id=++sequence;t.bookmarked=name!=null&&name.startsWith("★ ");t.name=shortName(t.bookmarked?name.substring(2):name);t.url=url;t.raw=raw;t.protocol=protocol;if(bytes()+t.bytes()>MAX_BYTES)throw new IllegalArgumentException("Repeater workspace memory limit reached");tabs.add(t);selected=t.id;return t.id;}
    public synchronized void addImported(List<com.ccs.sprig.core.importer.RequestImporter.Request> requests){
        if(tabs.size()+requests.size()>MAX_TABS)throw new IllegalArgumentException("At most 8 Repeater tabs");long total=bytes();for(com.ccs.sprig.core.importer.RequestImporter.Request r:requests){check(r.url,r.raw,r.protocol);total+=2L*(8+r.url.length()+r.raw.length()+r.protocol.length());}if(total>MAX_BYTES)throw new IllegalArgumentException("Repeater workspace memory limit reached");for(com.ccs.sprig.core.importer.RequestImporter.Request r:requests)add("Imported",r.url,r.raw,r.protocol);
    }
    public synchronized void update(long id,String url,String raw,String protocol){check(url,raw,protocol);Mutable t=find(id);if(t==null)return;long old=2L*(t.url.length()+t.raw.length()+t.protocol.length()),next=2L*(url.length()+raw.length()+protocol.length());if(bytes()-old+next>MAX_BYTES)throw new IllegalArgumentException("Repeater workspace memory limit reached");t.url=url;t.raw=raw;t.protocol=protocol;}
    public synchronized void select(long id){if(find(id)==null)throw new IllegalArgumentException("Tab was closed");selected=id;}
    public synchronized void close(long id){Mutable t=find(id);if(t!=null)tabs.remove(t);if(selected==id)selected=tabs.isEmpty()?0:tabs.get(0).id;}
    public synchronized void bookmark(long id){Mutable t=find(id);if(t!=null)t.bookmarked=!t.bookmarked;}
    public synchronized void rename(long id,String name){Mutable t=find(id);if(t!=null)t.name=shortName(name);}
    public synchronized void checkpoint(long id){Mutable t=find(id);if(t==null)return;if(!t.revisions.isEmpty()){Revision r=t.revisions.get(0);if(r.url.equals(t.url)&&r.raw.equals(t.raw)&&r.protocol.equals(t.protocol))return;}Revision r=new Revision(t.url,t.raw,t.protocol);while(!t.revisions.isEmpty()&&(t.revisions.size()>=MAX_REVISIONS||bytes()+r.bytes()>MAX_BYTES))t.revisions.remove(t.revisions.size()-1);if(bytes()+r.bytes()>MAX_BYTES)throw new IllegalArgumentException("History memory limit reached");t.revisions.add(0,r);}
    public synchronized void response(long id,String response,String meta){Mutable t=find(id);if(t==null)return;String value=response.substring(0,Math.min(response.length(),256*1024));if(value.length()!=response.length())value+="\n[response view truncated at 256 KiB]";long next=2L*(value.length()+meta.length());while(!t.revisions.isEmpty()&&bytes()-2L*(t.response.length()+t.meta.length())+next>MAX_BYTES)t.revisions.remove(t.revisions.size()-1);if(bytes()-2L*(t.response.length()+t.meta.length())+next>MAX_BYTES){value="[response omitted: workspace memory limit]";}t.response=value;t.meta=meta;}
    public synchronized void clear(){tabs.clear();selected=0;}
    private long bytes(){long b=0;for(Mutable t:tabs)b+=t.bytes();return b;}
    private Mutable find(long id){for(Mutable t:tabs)if(t.id==id)return t;return null;}
    private static void check(String url,String raw,String protocol){if(url==null||raw==null||protocol==null||url.length()>8192||raw.length()>MAX_TEXT||!List.of("AUTO","HTTP/1.1","HTTP/2","HTTP/3").contains(protocol))throw new IllegalArgumentException("Invalid Repeater draft or size limit exceeded");}
    private static String shortName(String name){if(name==null||name.trim().isEmpty())return "Request";return name.trim().substring(0,Math.min(name.trim().length(),80));}
}
