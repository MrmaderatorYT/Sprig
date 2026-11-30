# Opt-in instrumentation only: fixture trust is supplied by test APK code, never production UI.
# These preserve two reflection boundaries; no trust-all or custom test CA is packaged in the app.
-keepclassmembers class com.ccs.sprig.core.proxy.ProxyServer {
    <init>(com.ccs.sprig.core.model.SessionStore, com.ccs.sprig.core.InterceptController, java.io.File, com.ccs.sprig.core.proxy.SocketProtector, javax.net.ssl.SSLSocketFactory);
}
-keepclassmembers class com.ccs.sprig.SprigApp {
    com.ccs.sprig.core.proxy.ProxyServer *;
}
# Test APK calls these APIs after the target has been shrunk. Keep only its public
# fixture-facing surface; private protocol implementations remain optimized.
-keepclassmembers class com.ccs.sprig.SprigApp { public *; }
-keepclassmembers class com.ccs.sprig.core.proxy.ProxyServer { public *; }
-keepclassmembers class com.ccs.sprig.core.proxy.CertificateAuthority { public *; }
-keepclassmembers class com.ccs.sprig.core.model.SessionStore { public *; }
-keepclassmembers class com.ccs.sprig.core.model.Exchange { public *; }
-keepclassmembers class com.ccs.sprig.core.InterceptController { public *; }
-keepclassmembers class com.ccs.sprig.core.http3.Http3Client { public *; }
-keepclassmembers class com.ccs.sprig.core.websocket.WebSocketHub { public *; }
-keepclassmembers class com.ccs.sprig.core.websocket.WebSocketHub$Session { public *; }
-keepclassmembers class com.ccs.sprig.core.websocket.WebSocketHub$Message { public *; }
-keepclassmembers class com.ccs.sprig.vpn.CaptureVpnService { public *; }
-keep interface com.ccs.sprig.core.proxy.SocketProtector { public *; }
