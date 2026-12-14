# Keep the @JavascriptInterface bridge (legacy WebView fallback) reachable from JS.
-keepclassmembers class ai.arena.app.LegacyBridge {
    @android.webkit.JavascriptInterface <methods>;
}