package com.ccs.sprig.core.scanner;

/** Check-local review guidance; a CWE reference classifies a lead, not proof of exploitability. */
final class FindingGuidance {
    final String cwe,remediation;
    private FindingGuidance(String cwe,String remediation){this.cwe=cwe;this.remediation=remediation;}
    static FindingGuidance forCheck(String id){
        if(id.startsWith("sql-"))return new FindingGuidance("CWE-89","Use parameterized database queries. Confirm the probe/control differential in the application and inspect server-side query construction before assigning a vulnerability.");
        if(id.equals("external-redirect"))return new FindingGuidance("CWE-601","Resolve redirect destinations against a strict allowlist or use server-side destination identifiers. Reject unexpected schemes and external origins.");
        if(id.equals("response-header-injection"))return new FindingGuidance("CWE-113","Reject CR and LF in response-header values and construct headers with framework APIs. Retest percent-decoding boundaries.");
        if(id.equals("cors-reflected-credentials"))return new FindingGuidance("CWE-942","Allow only explicit trusted origins; avoid reflecting arbitrary Origin values with credentials. Confirm exposure with a real browser and the endpoint's authentication rules.");
        if(id.equals("template-arithmetic-differential"))return new FindingGuidance("CWE-1336","Keep user input as template data rather than template source. Review the responsible renderer; arithmetic evaluation alone does not establish code execution.");
        if(id.equals("html-reflection")||id.equals("input-reflection")||id.equals("dom-source-sink-observation"))return new FindingGuidance("CWE-79","Apply context-appropriate output encoding and safe DOM APIs. Verify actual parser context and browser execution before classifying the observation as XSS.");
        if(id.equals("csrf-form-observation"))return new FindingGuidance("CWE-352","Review anti-CSRF tokens, SameSite cookies and Origin validation. A token-name heuristic does not establish that the form lacks CSRF protection.");
        if(id.equals("directory-listing"))return new FindingGuidance("CWE-548","Disable unintended directory indexes and restrict access to sensitive files. Verify that the listing is not an intentional public index.");
        if(id.equals("private-key-disclosure")||id.contains("debug")||id.contains("stack"))return new FindingGuidance("CWE-200","Remove sensitive secrets and detailed diagnostics from public responses. If a real private key was exposed, revoke and rotate it; first exclude documentation and test fixtures.");
        return new FindingGuidance("","Review applicability and deployment context using the referenced requests. A reported observation is not automatically an exploitable vulnerability.");
    }
}
