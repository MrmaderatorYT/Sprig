package com.ccs.sprig.core.scanner;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Stable check identifiers form the configuration/report boundary. Extended probes are opt-in. */
public final class CheckRegistry {
    public static final class Definition {
        public final String id,title,description;
        public final boolean active,defaultEnabled;
        /** Makes the target read a file, run a command or perform an out-of-band call; needs a separate opt-in. */
        public final boolean intrusive;
        /** Needs the user's own Collaborator session. */
        public final boolean needsOob;
        private Definition(String id,String title,String description,boolean active,boolean enabled){this(id,title,description,active,enabled,false,false);}
        private Definition(String id,String title,String description,boolean active,boolean enabled,boolean intrusive,boolean oob){this.id=id;this.title=title;this.description=description;this.active=active;defaultEnabled=enabled;this.intrusive=intrusive;needsOob=oob;}
    }
    private static final List<Definition> CHECKS;
    static {
        List<Definition> checks=new ArrayList<>();
        checks.add(new Definition("headers","Security headers and cookies","Passive response hardening observations.",false,true));
        checks.add(new Definition("reflection","Contextual reflection","Harmless marker reflection; reports HTML/attribute/JavaScript context, never execution.",true,true));
        checks.add(new Definition("sql-error","SQL error differential","Apostrophe and benign control; no extraction or time-delay SQL.",true,true));
        checks.add(new Definition("redirect","External redirect","Unique reserved-domain target; external Location is not followed.",true,true));
        checks.add(new Definition("cors","Credentialed CORS","Two distinct origins must both be reflected with credentials enabled.",true,true));
        checks.add(new Definition("template","Template arithmetic","Harmless arithmetic expressions in common template syntaxes and a literal control; no function calls or commands.",true,false));
        checks.add(new Definition("template-error","Template engine errors","Malformed template syntax and engine-specific error signatures; no evaluation is attempted.",true,false));
        checks.add(new Definition("crlf","Response header injection","Encoded line-break marker compared with a harmless control.",true,false));
        checks.add(new Definition("host-header","Forwarded-host reflection","Unique X-Forwarded-Host markers with no-cache headers; no shared-cache retrieval or poisoning.",true,false));
        checks.add(new Definition("methods","OPTIONS and TRACE","Bounded method discovery and credential-free TRACE marker reflection.",true,false));
        checks.add(new Definition("sql-boolean","Boolean SQL differential","Numeric points only; repeated baseline/true/false pairs. Tentative lead, no delays or extraction.",true,false));
        checks.add(new Definition("xss-context","Reflected XSS breakout","After a reflection, tests which of < > \" ' ` survive unencoded in that context. No script is executed.",true,false));
        checks.add(new Definition("nosql","NoSQL injection","MongoDB-style operator differential and database error signatures. No data is changed.",true,false));
        checks.add(new Definition("xpath","XPath injection errors","Quote probes and XPath processor error signatures with a benign control.",true,false));
        checks.add(new Definition("ldap","LDAP injection errors","Filter metacharacters and LDAP error signatures with a benign control.",true,false));
        checks.add(new Definition("xxe","XML entity expansion","Captured XML bodies only: split internal entities whose expansion is observable. No external resource is read.",true,false));
        checks.add(new Definition("deserialization","Serialized objects","Recognizes Java, .NET, PHP, Python and Ruby serialized values; truncated copies look for deserializer errors.",true,false));
        checks.add(new Definition("jwt","JWT signature handling","Captured JWTs: offline weak-secret check, then unsigned and invalid-signature copies compared with baseline.",true,false));
        checks.add(new Definition("graphql","GraphQL introspection","GraphQL-like paths only: one read-only introspection query.",true,false));
        checks.add(new Definition("path-traversal","Path traversal (file read)","Asks the target for a well-known system file (/etc/passwd or win.ini) through traversal sequences.",true,false,true,false));
        checks.add(new Definition("os-command","OS command injection","Runs echo/sleep through shell metacharacters and confirms output or delay. Executes commands on the target.",true,false,true,false));
        checks.add(new Definition("xxe-file","XXE file read","Captured XML bodies only: external entities pointing at a well-known system file.",true,false,true,false));
        checks.add(new Definition("oob-interaction","Out-of-band interactions","URL, XML and header payloads that point at your own Collaborator; interactions are correlated after the crawl.",true,false,false,true));
        checks.add(new Definition("oob-intrusive","Out-of-band command and SQL","nslookup, database UNC/DNS and JNDI payloads pointing at your own Collaborator. Executes on the target if vulnerable.",true,false,true,true));
        checks.add(new Definition("cache","Cache policy observations","Cache headers on authenticated or sensitive responses; no cache poisoning.",false,false));
        checks.add(new Definition("disclosure","Sensitive data and debug disclosures","Private-key blocks are redacted; stack traces and debug pages are heuristic observations.",false,false));
        checks.add(new Definition("directory","Directory listing","Recognizable index title and parent-directory indicators.",false,false));
        checks.add(new Definition("csrf","CSRF form audit","State-changing forms and apparent token absence; no form submission.",false,false));
        checks.add(new Definition("dom","DOM source observations","Source and dangerous-sink patterns; does not execute JavaScript or prove dataflow.",false,false));
        checks.add(new Definition("oast","User-provided callback probe","Submits only your configured callback address; an HTTP response is not proof of a callback.",true,false));
        CHECKS=Collections.unmodifiableList(checks);
    }
    private CheckRegistry(){ }
    public static List<Definition> all(){return CHECKS;}
    public static Set<String> defaultIds(){Set<String> ids=new LinkedHashSet<>();for(Definition d:CHECKS)if(d.defaultEnabled)ids.add(d.id);return ids;}
    public static boolean known(String id){return find(id)!=null;}
    public static Definition find(String id){for(Definition d:CHECKS)if(d.id.equals(id))return d;return null;}
}
