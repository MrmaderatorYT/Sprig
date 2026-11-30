package com.ccs.sprig.core.intruder;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/** Bounded Retry-After parsing for an explicitly enabled global attack cooldown. */
final class RetryAfter {
    static final long MAX_MILLIS=60000, DEFAULT_MILLIS=1000;
    private RetryAfter(){}
    static long delayMillis(String headers,long nowMillis){
        if(headers==null||headers.length()>64*1024)return DEFAULT_MILLIS;
        long result=-1;
        for(int from=0;from<headers.length();){
            int end=headers.indexOf('\n',from);if(end<0)end=headers.length();int colon=headers.indexOf(':',from);
            if(colon>=from&&colon<end&&colon-from==11&&headers.regionMatches(true,from,"Retry-After",0,11)){
                String value=headers.substring(colon+1,end).trim();if(value.length()<=128){long parsed=value(value,nowMillis);if(parsed>=0)result=Math.max(result,parsed);}
            }
            from=end+1;
        }
        return result<0?DEFAULT_MILLIS:result;
    }
    private static long value(String value,long nowMillis){
        if(value.isEmpty())return -1;boolean numeric=true;long seconds=0;
        for(int i=0;i<value.length();i++){char c=value.charAt(i);if(c<'0'||c>'9'){numeric=false;break;}seconds=Math.min(60,seconds*10+c-'0');}
        if(numeric)return seconds*1000;
        try{long target=ZonedDateTime.parse(value,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();if(target<=nowMillis)return 0;return target-nowMillis<0?MAX_MILLIS:Math.min(MAX_MILLIS,target-nowMillis);}
        catch(DateTimeParseException|ArithmeticException error){return -1;}
    }
}
