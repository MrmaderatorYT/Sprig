package com.ccs.sprig.ui;

import androidx.recyclerview.widget.DiffUtil;
import com.ccs.sprig.core.model.Exchange;
import java.util.List;
import java.util.Objects;

/** Read-only snapshots; body identity is meaningful because published capture arrays are immutable. */
final class HistoryDiff extends DiffUtil.Callback {
    private final List<Exchange> before,after;
    HistoryDiff(List<Exchange> before,List<Exchange> after){this.before=before;this.after=after;}
    @Override public int getOldListSize(){return before.size();}
    @Override public int getNewListSize(){return after.size();}
    @Override public boolean areItemsTheSame(int a,int b){return before.get(a).id==after.get(b).id;}
    @Override public boolean areContentsTheSame(int a,int b){Exchange x=before.get(a),y=after.get(b);return x.status==y.status&&x.durationMillis==y.durationMillis&&x.tls==y.tls&&x.truncated==y.truncated&&Objects.equals(x.method,y.method)&&Objects.equals(x.url,y.url)&&Objects.equals(x.protocol,y.protocol)&&Objects.equals(x.upstreamProtocol,y.upstreamProtocol)&&Objects.equals(x.error,y.error)&&Objects.equals(x.requestHeaders,y.requestHeaders)&&Objects.equals(x.responseHeaders,y.responseHeaders)&&x.requestBody==y.requestBody&&x.responseBody==y.responseBody;}
}
