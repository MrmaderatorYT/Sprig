package com.ccs.sprig.core.scanner;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.LinkedHashMap;
import java.util.Map;

/** Immutable process-local report. Export is explicit and may contain sensitive target URLs. */
public final class ScanReport {
    public final String seedUrl, state;
    public final long startedMillis, finishedMillis;
    public final int requests, pages;
    public final List<Finding> findings;
    public final List<String> errors, visitedUrls;
    public final Map<String,Integer> checkRequests;
    public final List<String> enabledChecks;
    ScanReport(String seedUrl,String state,long started,long finished,int requests,int pages,
            List<Finding> findings,List<String> errors,List<String> visited) {
        this(seedUrl,state,started,finished,requests,pages,findings,errors,visited,Collections.emptyMap(),Collections.emptyList());
    }
    ScanReport(String seedUrl,String state,long started,long finished,int requests,int pages,List<Finding> findings,List<String> errors,List<String> visited,Map<String,Integer> checkRequests,List<String> checks){
        this.seedUrl=seedUrl;this.state=state;this.startedMillis=started;this.finishedMillis=finished;
        this.requests=requests;this.pages=pages;
        this.findings=Collections.unmodifiableList(new ArrayList<>(findings));
        this.errors=Collections.unmodifiableList(new ArrayList<>(errors));
        this.visitedUrls=Collections.unmodifiableList(new ArrayList<>(visited));
        this.checkRequests=Collections.unmodifiableMap(new LinkedHashMap<>(checkRequests));this.enabledChecks=Collections.unmodifiableList(new ArrayList<>(checks));
    }
    /** Immutable triage snapshot; no requests are sent and automatic confidence is preserved. */
    public ScanReport withReview(long findingId,Finding.Review review){
        List<Finding> revised=new ArrayList<>(findings.size());boolean found=false;
        for(Finding finding:findings){if(finding.id==findingId){revised.add(finding.withReview(review));found=true;}else revised.add(finding);}
        if(!found)throw new IllegalArgumentException("Finding is not in this report");
        return new ScanReport(seedUrl,state,startedMillis,finishedMillis,requests,pages,revised,errors,visitedUrls,checkRequests,enabledChecks);
    }
    public void writeJson(OutputStream output) throws IOException {
        Writer w=new OutputStreamWriter(output,StandardCharsets.UTF_8);
        w.write("{\"format\":\"sprig-scan-1\",\"seedUrl\":");quote(w,seedUrl);
        w.write(",\"state\":");quote(w,state);w.write(",\"startedMillis\":"+startedMillis+",\"finishedMillis\":"+finishedMillis+
                ",\"requests\":"+requests+",\"pages\":"+pages+",\"findings\":[");
        boolean first=true;
        for(Finding f:findings) {
            if(!first)w.write(',');first=false;
            w.write("{\"id\":"+f.id+",\"checkId\":");quote(w,f.checkId);
            field(w,"fingerprint",f.fingerprint);field(w,"review",f.review.name());field(w,"cwe",f.cwe);field(w,"remediation",f.remediation);
            field(w,"severity",f.severity);field(w,"confidence",f.confidence);field(w,"title",f.title);
            field(w,"detail",f.detail);field(w,"url",f.url);field(w,"parameter",f.parameter);field(w,"evidence",f.evidence);
            w.write(",\"baselineExchangeId\":"+f.baselineExchangeId+",\"probeExchangeId\":"+f.probeExchangeId+",\"evidenceExchangeIds\":[");boolean idFirst=true;for(long id:f.evidenceExchangeIds){if(!idFirst)w.write(',');idFirst=false;w.write(Long.toString(id));}w.write("]}");
        }
        w.write("],\"errors\":");strings(w,errors);w.write(",\"visitedUrls\":");strings(w,visitedUrls);w.write(",\"enabledChecks\":");strings(w,enabledChecks);w.write(",\"checkRequests\":{");boolean firstCheck=true;for(Map.Entry<String,Integer> entry:checkRequests.entrySet()){if(!firstCheck)w.write(',');firstCheck=false;quote(w,entry.getKey());w.write(':'+entry.getValue().toString());}w.write("}}");w.flush();
    }
    public void writeCsv(OutputStream output)throws IOException{
        Writer w=new OutputStreamWriter(output,StandardCharsets.UTF_8);w.write("id,check,severity,confidence,title,detail,url,parameter,evidence,exchange_ids,review,fingerprint,cwe,remediation\r\n");
        for(Finding f:findings){String[] fields={Long.toString(f.id),f.checkId,f.severity,f.confidence,f.title,f.detail,f.url,f.parameter,f.evidence,f.evidenceExchangeIds.toString(),f.review.name(),f.fingerprint,f.cwe,f.remediation};for(int i=0;i<fields.length;i++){if(i>0)w.write(',');csv(w,fields[i]);}w.write("\r\n");}w.flush();
    }
    /** Findings ordered High, Medium, Low, Info, then by id; the report's own list keeps discovery order. */
    public List<Finding> bySeverity(){List<Finding> sorted=new ArrayList<>(findings);sorted.sort((a,b)->a.severity.equals(b.severity)?Long.compare(a.id,b.id):Integer.compare(rank(a.severity),rank(b.severity)));return sorted;}
    private static int rank(String severity){switch(severity){case "High":return 0;case "Medium":return 1;case "Low":return 2;default:return 3;}}
    public void writeHtml(OutputStream output)throws IOException{
        Writer w=new OutputStreamWriter(output,StandardCharsets.UTF_8);
        w.write("<!doctype html><html lang=\"en\"><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width\"><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'\"><title>Sprig scan report</title><style>body{font:16px system-ui;background:#101411;color:#e1e8df;max-width:1000px;margin:40px auto;padding:0 24px}article{background:#1b211d;padding:20px;border-radius:18px;margin:16px 0}h1,h2{color:#b6f3c6}pre{white-space:pre-wrap;overflow-wrap:anywhere;color:#b5ccb8}small{color:#a9b7ad}table{border-collapse:collapse;margin:12px 0}td,th{border:1px solid #33403a;padding:6px 12px;text-align:left}a{color:#b6f3c6}.High{color:#ffb4ab}.Medium{color:#ffd58a}</style><h1>Sprig scan report</h1><p>");
        html(w,seedUrl);w.write("</p><small>");html(w,state+" · "+pages+" pages · "+requests+" requests · started "+startedMillis+(finishedMillis>0?" · finished "+finishedMillis:""));w.write("</small>");
        w.write("<p><small>Automated findings are leads with evidence references. Confidence describes the scanner's evidence, not a confirmed vulnerability. Review each request before reporting.</small></p>");
        String[] severities={"High","Medium","Low","Info"},confidences={"Certain","Firm","Tentative","Observation"};
        w.write("<table><tr><th>Severity</th>");for(String c:confidences){w.write("<th>");html(w,c);w.write("</th>");}w.write("<th>Total</th></tr>");
        for(String severity:severities){w.write("<tr><td class=\""+severity+"\">");html(w,severity);w.write("</td>");int total=0;for(String c:confidences){int n=0;for(Finding f:findings)if(f.severity.equals(severity)&&f.confidence.equals(c))n++;total+=n;w.write("<td>"+n+"</td>");}w.write("<td>"+total+"</td></tr>");}
        w.write("</table>");List<Finding> sorted=bySeverity();
        if(!sorted.isEmpty()){w.write("<h2>Contents</h2><ol>");for(Finding f:sorted){w.write("<li><a href=\"#f"+f.id+"\">");html(w,f.severity+" · "+f.title);w.write("</a></li>");}w.write("</ol>");}
        for(Finding f:sorted){w.write("<article id=\"f"+f.id+"\"><small class=\""+(rank(f.severity)<2?f.severity:"")+"\">");html(w,f.severity+" · "+f.confidence+" · "+f.checkId+" · Review: "+f.review.name());w.write("</small><h2>");html(w,f.title);w.write("</h2><p>");html(w,f.detail);w.write("</p><p>");html(w,(f.cwe.isEmpty()?"":f.cwe+" · ")+f.remediation);w.write("</p><pre>");html(w,f.url+"\n"+f.parameter+"\n"+f.evidence+"\nExchange IDs: "+f.evidenceExchangeIds);w.write("</pre></article>");}
        if(!errors.isEmpty()){w.write("<h2>Transport notes</h2><pre>");html(w,String.join("\n",errors));w.write("</pre>");}
        w.write("</html>");w.flush();
    }
    /** XML 1.0 export; characters that XML cannot carry are dropped rather than written raw. */
    public void writeXml(OutputStream output)throws IOException{
        Writer w=new OutputStreamWriter(output,StandardCharsets.UTF_8);
        w.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<sprigScan format=\"sprig-scan-xml-1\" seedUrl=\"");xml(w,seedUrl);w.write("\" state=\"");xml(w,state);
        w.write("\" startedMillis=\""+startedMillis+"\" finishedMillis=\""+finishedMillis+"\" requests=\""+requests+"\" pages=\""+pages+"\">\n");
        for(Finding f:bySeverity()){
            w.write("  <finding id=\""+f.id+"\" check=\"");xml(w,f.checkId);w.write("\" severity=\"");xml(w,f.severity);w.write("\" confidence=\"");xml(w,f.confidence);w.write("\" review=\"");xml(w,f.review.name());w.write("\" fingerprint=\"");xml(w,f.fingerprint);w.write("\" cwe=\"");xml(w,f.cwe);w.write("\">\n");
            element(w,"title",f.title);element(w,"detail",f.detail);element(w,"url",f.url);element(w,"parameter",f.parameter);element(w,"evidence",f.evidence);element(w,"remediation",f.remediation);
            StringBuilder ids=new StringBuilder();for(long id:f.evidenceExchangeIds){if(ids.length()>0)ids.append(' ');ids.append(id);}element(w,"exchangeIds",ids.toString());w.write("  </finding>\n");
        }
        w.write("  <errors>\n");for(String e:errors)element(w,"error",e);w.write("  </errors>\n  <visited>\n");for(String u:visitedUrls)element(w,"url",u);w.write("  </visited>\n</sprigScan>\n");w.flush();
    }
    private static void element(Writer w,String name,String value)throws IOException{w.write("    <"+name+">");xml(w,value);w.write("</"+name+">\n");}
    static void xml(Writer w,String value)throws IOException{
        if(value==null)return;
        for(int i=0;i<value.length();i++){
            char c=value.charAt(i);
            if(Character.isHighSurrogate(c)&&i+1<value.length()&&Character.isLowSurrogate(value.charAt(i+1))){w.write(c);w.write(value.charAt(++i));continue;}
            if(Character.isSurrogate(c)||(c<0x20&&c!='\t'&&c!='\n'&&c!='\r')||c==0xFFFE||c==0xFFFF)continue;
            switch(c){case '&':w.write("&amp;");break;case '<':w.write("&lt;");break;case '>':w.write("&gt;");break;case '"':w.write("&quot;");break;case '\'':w.write("&apos;");break;default:w.write(c);}
        }
    }
    private static void csv(Writer w,String value)throws IOException{if(!value.isEmpty()&&"=+-@\t\r".indexOf(value.charAt(0))>=0)value="'"+value;w.write('"');w.write(value.replace("\"","\"\""));w.write('"');}
    private static void html(Writer w,String value)throws IOException{w.write(value.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;"));}
    private static void field(Writer w,String name,String value)throws IOException {w.write(",\"");w.write(name);w.write("\":");quote(w,value);}
    private static void strings(Writer w,List<String> values)throws IOException {
        w.write('[');boolean first=true;for(String s:values){if(!first)w.write(',');first=false;quote(w,s);}w.write(']');
    }
    private static void quote(Writer w,String text)throws IOException {
        w.write('"');
        if(text!=null)for(int i=0;i<text.length();i++) {
            char c=text.charAt(i);
            switch(c) {
                case '"':w.write("\\\"");break;case '\\':w.write("\\\\");break;
                case '\n':w.write("\\n");break;case '\r':w.write("\\r");break;case '\t':w.write("\\t");break;
                default:if(c<32||Character.isSurrogate(c))w.write(String.format(Locale.ROOT,"\\u%04x",(int)c));else w.write(c);
            }
        }
        w.write('"');
    }
}
