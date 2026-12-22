package com.ccs.sprig.core.discovery;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Sprig's own short list of common web paths, ordered roughly by how often they exist. */
public final class DiscoveryWordlist {
    private DiscoveryWordlist() { }

    public static final List<String> COMMON = Collections.unmodifiableList(Arrays.asList(
            "admin", "api", "login", "static", "assets", "images", "img", "css", "js", "uploads", "upload", "files", "file",
            "backup", "backups", "old", "new", "test", "tests", "dev", "debug", "tmp", "temp", "private", "public", "config",
            "configs", "conf", "settings", "setup", "install", "docs", "doc", "documentation", "help", "status", "health",
            "healthz", "metrics", "monitor", "server-status", "server-info", "info", "phpinfo.php", "robots.txt", "sitemap.xml",
            "crossdomain.xml", "clientaccesspolicy.xml", "security.txt", ".well-known", ".git", ".git/HEAD", ".svn", ".hg",
            ".env", ".env.local", ".env.backup", ".htaccess", ".htpasswd", ".DS_Store", "web.config", "app", "application",
            "apps", "dashboard", "panel", "cpanel", "console", "manager", "management", "administrator", "admin-console",
            "adminpanel", "user", "users", "account", "accounts", "profile", "profiles", "member", "members", "register",
            "signup", "signin", "auth", "oauth", "sso", "saml", "token", "tokens", "session", "sessions", "password",
            "forgot", "recover", "v1", "v2", "v3", "api/v1", "api/v2", "rest", "graphql", "graphiql", "swagger", "swagger-ui",
            "swagger.json", "swagger.yaml", "openapi.json", "openapi.yaml", "api-docs", "redoc", "wsdl", "soap", "rpc",
            "jsonrpc", "xmlrpc.php", "cgi-bin", "bin", "include", "includes", "inc", "lib", "libs", "library", "vendor",
            "node_modules", "bower_components", "src", "source", "dist", "build", "out", "release", "releases", "download",
            "downloads", "export", "exports", "import", "media", "content", "data", "db", "database", "sql", "dump",
            "dump.sql", "database.sql", "backup.sql", "backup.zip", "backup.tar.gz", "site.zip", "www.zip", "archive",
            "archives", "log", "logs", "error", "errors", "error_log", "access_log", "trace", "actuator", "actuator/health",
            "actuator/env", "actuator/info", "jolokia", "env", "wp-admin", "wp-login.php", "wp-content",
            "wp-includes", "wp-json", "wordpress", "blog", "news", "forum", "shop", "store", "cart", "checkout", "order",
            "orders", "payment", "payments", "billing", "invoice", "invoices", "search", "feed", "rss", "atom", "portal",
            "intranet", "internal", "staff", "employee", "hr", "support", "contact", "about", "home", "index.php",
            "index.html", "default.aspx", "main", "web", "www", "site", "sites", "cms", "editor", "fckeditor", "ckeditor",
            "tinymce", "filemanager", "phpmyadmin", "pma", "adminer.php", "mysql", "pgadmin", "solr", "elasticsearch",
            "kibana", "grafana", "prometheus", "jenkins", "gitlab", "jira", "confluence", "sonar", "nexus", "artifactory",
            "webdav", "ftp", "mail", "email", "webmail", "smtp", "socket", "socket.io", "ws", "websocket", "hub", "signalr",
            "chat", "notifications", "events", "webhook", "webhooks", "callback", "callbacks", "redirect", "proxy", "cache",
            "cdn", "fonts", "icons", "favicon.ico", "manifest.json", "service-worker.js", "sw.js", "package.json",
            "composer.json", "yarn.lock", "Dockerfile", "docker-compose.yml", ".dockerignore", ".gitignore", "Makefile",
            "README", "README.md", "CHANGELOG", "CHANGELOG.md", "LICENSE", "license.txt", "readme.html", "version",
            "VERSION", "build.json", "config.json", "settings.json", "app.config", "config.php", "config.yml", "config.yaml",
            "application.yml", "application.properties", "secrets", "keys", "certs", "ssl", "private.key", "id_rsa",
            "report", "reports", "stats", "statistics", "analytics", "tracking", "beta", "alpha", "staging", "stage", "uat",
            "qa", "demo", "sandbox", "example", "examples", "sample", "samples", "legacy", "v0", "mobile", "m", "ajax",
            "json", "xml", "services", "service", "ws.asmx", "service.svc", "handler", "handlers", "action", "actions",
            "controller", "controllers", "module", "modules", "plugin", "plugins", "extension", "extensions", "theme",
            "themes", "template", "templates", "views", "layout", "partials", "components", "widgets", "scripts", "styles",
            "storage", "shared", "common", "global", "resources", "res", "local", "localhost", "home.html", "test.php",
            "test.html", "info.php", "shell", "cmd", "exec", "run", "jobs", "queue", "tasks", "cron", "scheduler", "worker"));
}
