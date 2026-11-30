package com.ccs.sprig.projects;

import com.ccs.sprig.core.model.Exchange;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Explicit project snapshot; never contains running jobs, CA keys or settings. */
public final class ProjectSnapshot {
    public final String id, name;
    public final boolean archived;
    public final long updatedAt;
    /** Newest first, matching SessionStore.snapshot(). Body arrays are read-only. */
    public final List<Exchange> exchanges;
    public final List<Draft> drafts;
    public ProjectSnapshot(String id,String name,boolean archived,long updatedAt,List<Exchange> exchanges,List<Draft> drafts) {
        this.id=id;this.name=name;this.archived=archived;this.updatedAt=updatedAt;
        this.exchanges=Collections.unmodifiableList(new ArrayList<>(exchanges));
        this.drafts=Collections.unmodifiableList(new ArrayList<>(drafts));
    }
    public static final class Draft {
        public final String name,url,raw,protocol;
        public Draft(String name,String url,String raw,String protocol){this.name=name;this.url=url;this.raw=raw;this.protocol=protocol;}
    }
}
