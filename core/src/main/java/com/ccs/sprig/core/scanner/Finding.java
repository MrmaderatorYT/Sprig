package com.ccs.sprig.core.scanner;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Evidence-backed result; confidence distinguishes an observation from a suspected vulnerability. */
public final class Finding {
    public enum Review { UNREVIEWED, CONFIRMED, FALSE_POSITIVE, ACCEPTED_RISK }
    public final Review review;
    public final String fingerprint,cwe,remediation;
    public final long id, baselineExchangeId, probeExchangeId;
    public final String checkId, severity, confidence, title, detail, url, parameter, evidence;
    public final List<Long> evidenceExchangeIds;
    Finding(long id, String checkId, String severity, String confidence, String title, String detail,
            String url, String parameter, String evidence, long baselineExchangeId, long probeExchangeId) {
        this(id,checkId,severity,confidence,title,detail,url,parameter,evidence,baselineExchangeId,probeExchangeId,new long[0]);
    }
    Finding(long id,String checkId,String severity,String confidence,String title,String detail,String url,String parameter,
            String evidence,long baselineExchangeId,long probeExchangeId,long...additionalIds){
        this(id,checkId,severity,confidence,title,detail,url,parameter,evidence,baselineExchangeId,probeExchangeId,Review.UNREVIEWED,additionalIds);
    }
    private Finding(long id,String checkId,String severity,String confidence,String title,String detail,String url,String parameter,
            String evidence,long baselineExchangeId,long probeExchangeId,Review review,long...additionalIds){
        this.review=review;FindingGuidance guidance=FindingGuidance.forCheck(checkId);cwe=guidance.cwe;remediation=guidance.remediation;
        fingerprint=fingerprint(checkId,url,parameter);
        this.id=id;this.checkId=checkId;this.severity=severity;this.confidence=confidence;
        this.title=title;this.detail=detail;this.url=url;this.parameter=parameter;
        this.evidence=evidence;this.baselineExchangeId=baselineExchangeId;this.probeExchangeId=probeExchangeId;
        Set<Long> ids=new LinkedHashSet<>();if(baselineExchangeId>0)ids.add(baselineExchangeId);if(probeExchangeId>0)ids.add(probeExchangeId);
        for(long value:additionalIds)if(value>0&&ids.size()<16)ids.add(value);
        evidenceExchangeIds=Collections.unmodifiableList(new ArrayList<>(ids));
    }
    Finding withId(long value) {long[] ids=new long[evidenceExchangeIds.size()];for(int i=0;i<ids.length;i++)ids[i]=evidenceExchangeIds.get(i);return new Finding(value,checkId,severity,confidence,title,detail,url,parameter,evidence,baselineExchangeId,probeExchangeId,review,ids);}

    /** A review is a user's judgment; it never upgrades the scanner's evidence confidence. */
    public Finding withReview(Review value){
        if(value==null)throw new IllegalArgumentException("Review state required");
        long[] ids=new long[evidenceExchangeIds.size()];for(int i=0;i<ids.length;i++)ids[i]=evidenceExchangeIds.get(i);
        return new Finding(id,checkId,severity,confidence,title,detail,url,parameter,evidence,baselineExchangeId,probeExchangeId,value,ids);
    }
    private static String fingerprint(String check,String url,String point){
        try{
            // Full canonical URL retains query values: findings from distinct resources are not merged.
            java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash=digest.digest((check+'\n'+url+'\n'+point).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            char[] digits="0123456789abcdef".toCharArray(),out=new char[hash.length*2];
            for(int i=0;i<hash.length;i++){out[2*i]=digits[(hash[i]>>>4)&15];out[2*i+1]=digits[hash[i]&15];}return new String(out);
        }catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }
}
