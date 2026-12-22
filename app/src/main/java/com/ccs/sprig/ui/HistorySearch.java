package com.ccs.sprig.ui;

import com.ccs.sprig.core.codec.ContentDecoder;
import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.text.CaptureTextSearch;
import java.util.ArrayList;
import java.util.List;


/** Pure bounded-capture search; call on a worker. Bytes absent from a truncated capture cannot match. */
final class HistorySearch {
    static final int DECODED_SEARCH_LIMIT=1024*1024;
    private HistorySearch(){}
    static List<Exchange> filter(List<Exchange> all,String query,String filter){
        if(query.length()>200)throw new IllegalArgumentException("Search is limited to 200 characters");
        String needle=query.trim();CaptureTextSearch search=new CaptureTextSearch(needle);List<Exchange> result=new ArrayList<>();
        for(Exchange e:all){
            if(Thread.currentThread().isInterrupted())return List.of();
            if(filter.equals("HTTPS")&&!e.tls)continue;if(filter.equals("Errors")&&e.status<400&&(e.error==null||e.error.isEmpty()))continue;
            if(needle.isEmpty()||search.contains(e.method)||search.contains(e.url)||search.contains(Integer.toString(e.status))||search.contains(e.error)||search.contains(e.requestHeaders)||search.contains(e.responseHeaders)||search.containsUtf8(e.requestBody)||search.containsUtf8(e.responseBody)||decodedContains(search,e.requestHeaders,e.requestBody)||decodedContains(search,e.responseHeaders,e.responseBody))result.add(e);
        }
        return result;
    }
    /** Compressed captures are also searched through a bounded decoded view; wire bytes stay unchanged. */
    private static boolean decodedContains(CaptureTextSearch search,String head,byte[] body){
        if(body==null||body.length==0)return false;String encoding=ContentDecoder.contentEncoding(head);if(encoding.isEmpty())return false;
        ContentDecoder.Result view=ContentDecoder.decode(encoding,body,DECODED_SEARCH_LIMIT);return view.decoded&&search.containsUtf8(view.body);
    }
}
