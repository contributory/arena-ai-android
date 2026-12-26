package ai.arena.app

/**
 * Last-resort page rendered when the site cannot be reached at all.
 * It is plain HTML inside the WebView, so the app still shows nothing but web content.
 */
object OfflinePage {

    fun html(): String = """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<meta name="theme-color" content="#ffffff">
<title>Arena</title>
<style>
  :root { color-scheme: light dark; }
  * { box-sizing: border-box; }
  html, body { height: 100%; margin: 0; }
  body {
    display: flex; align-items: center; justify-content: center;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Helvetica Neue", Arial, sans-serif;
    background: #ffffff; color: #17161a; padding: 24px; text-align: center;
    -webkit-tap-highlight-color: transparent;
  }
  .box { max-width: 420px; }
  h1 { font-size: 20px; font-weight: 650; margin: 0 0 10px; letter-spacing: -.01em; }
  p { margin: 0 0 22px; font-size: 15px; line-height: 1.5; color: #6b6a72; }
  .retry {
    display: inline-block; padding: 11px 22px; border-radius: 999px;
    background: #17161a; color: #fff; text-decoration: none;
    font-size: 15px; font-weight: 600;
  }
  @media (prefers-color-scheme: dark) {
    body { background: #101014; color: #f2f1f5; }
    p { color: #9a99a3; }
    .retry { background: #f2f1f5; color: #101014; }
  }
</style>
</head>
<body>
  <div class="box">
    <h1>No connection</h1>
    <p>Could not load arena.ai. Check your network connection and try again.</p>
    <a class="retry" href="https://arena.ai/">Try again</a>
  </div>
<script>
  window.addEventListener('online', function () { location.replace('https://arena.ai/'); });
</script>
</body>
</html>
    """.trimIndent()
}