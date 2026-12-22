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
        if(id.equals("reflected-xss-breakout"))return new FindingGuidance("CWE-79","Encode output for the exact context (HTML text, attribute, JavaScript string) and prefer safe templating APIs. Confirm execution in a browser before rating impact.");
        if(id.startsWith("template-error"))return new FindingGuidance("CWE-1336","Never compile user input as template source; pass it as data. Verify which engine raised the error.");
        if(id.startsWith("nosql-"))return new FindingGuidance("CWE-943","Reject objects and operator keys where scalar values are expected, and build queries with typed parameters. Retest with the application's query layer in mind.");
        if(id.startsWith("xpath-"))return new FindingGuidance("CWE-643","Use parameterized XPath (variables) or strict input validation instead of string concatenation.");
        if(id.startsWith("ldap-"))return new FindingGuidance("CWE-90","Escape LDAP filter metacharacters (RFC 4515) or use the directory API's parameterized filters.");
        if(id.equals("xml-entity-expansion")||id.equals("xxe-file-read")||id.equals("oob-xxe"))return new FindingGuidance("CWE-611","Disable DTD processing and external entity resolution in the XML parser.");
        if(id.equals("serialized-object-observation")||id.equals("deserialization-error"))return new FindingGuidance("CWE-502","Do not deserialize untrusted data with native serializers; use data-only formats or sign and verify serialized state before use.");
        if(id.equals("jwt-weak-secret"))return new FindingGuidance("CWE-1391","Rotate to a long random signing key (at least 256 bits for HS256) or an asymmetric key, and revoke issued tokens.");
        if(id.startsWith("jwt-"))return new FindingGuidance("CWE-347","Verify every token's signature with a fixed, expected algorithm and reject alg none.");
        if(id.equals("graphql-introspection"))return new FindingGuidance("CWE-200","Disable introspection in production or restrict it to authorized clients; it is not an access control by itself.");
        if(id.equals("path-traversal-file-read"))return new FindingGuidance("CWE-22","Resolve user-supplied names against an allowlist or canonicalize and confine them to a base directory.");
        if(id.startsWith("os-command")||id.equals("oob-command"))return new FindingGuidance("CWE-78","Avoid shells; call programs with argument arrays and validate input against strict allowlists.");
        if(id.equals("oob-sql"))return new FindingGuidance("CWE-89","Use parameterized database queries and restrict outbound network functions of the database account.");
        if(id.equals("oob-jndi"))return new FindingGuidance("CWE-917","Upgrade the logging library, disable message lookups and block outbound LDAP/RMI from application servers.");
        if(id.equals("oob-http-interaction")||id.equals("oob-dns-interaction"))return new FindingGuidance("CWE-918","Restrict server-side fetches to an allowlist of destinations and block internal address ranges. Header-triggered interactions may come from logging or analytics systems; identify the caller.");
        return new FindingGuidance("","Review applicability and deployment context using the referenced requests. A reported observation is not automatically an exploitable vulnerability.");
    }
}
