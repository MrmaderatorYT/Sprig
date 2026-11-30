package com.ccs.sprig.core.importer;

import java.util.Locale;

/** Conservative explicit sharing preview. Bodies and query values are omitted, auth headers removed. */
public final class RequestRedactor {
    private RequestRedactor(){}
    public static String redact(String raw){
        if(raw==null||raw.length()>RequestImporter.MAX_REQUEST)throw new IllegalArgumentException("Request exceeds 1 MiB");
        int end=raw.indexOf("\r\n\r\n");if(end<0)end=raw.indexOf("\n\n");String headers=end<0?raw:raw.substring(0,end);
        StringBuilder out=new StringBuilder();String[] lines=headers.split("\\r?\\n",130);
        for(int i=0;i<lines.length;i++){
            String line=lines[i];if(i==0){int q=line.indexOf('?'),space=q<0?-1:line.indexOf(' ',q);if(q>=0&&space>q)line=line.substring(0,q)+"?[redacted]"+line.substring(space);out.append(line).append("\r\n");continue;}
            int colon=line.indexOf(':');if(colon<=0)continue;String name=line.substring(0,colon).toLowerCase(Locale.ROOT);
            if(name.equals("content-length")||name.equals("transfer-encoding"))continue;
            if(name.equals("authorization")||name.equals("proxy-authorization")||name.equals("cookie")||name.equals("set-cookie")||name.contains("token")||name.contains("api-key")||name.equals("referer"))out.append(line,0,colon+1).append(" [redacted]\r\n");else out.append(line).append("\r\n");
        }
        return out.append("\r\n[body omitted for sharing]\r\n").toString();
    }
}
