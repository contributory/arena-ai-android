# Arena AI for Android (unofficial web wrapper)

> **This is NOT an official app.**
>
> This is an **unofficial, personal project** and is **not affiliated with, endorsed by, sponsored
> by, or supported by Arena.ai** in any way. It is nothing more than a thin **WebView wrapper**
> around the public website **https://arena.ai/**. The app does **not** reimplement, modify, bundle,
> or redistribute any of Arena.ai's source code, assets, or data — it only renders the public web
> UI inside a WebView, exactly as a browser would.
>
> All trademarks, logos, content, and services are the property of their respective owners. Use at
> your own risk; the author is not responsible for any account, data, or other consequences.

An Android app that wraps **https://arena.ai/** into a native shell: launch it and you see the real
web UI — no address bar, no toolbar, no app dialogs — just the web content, edge to edge.

## Features

- **Website only.** The whole UI is a WebView showing arena.ai. No action bar, no address bar, no
  app navigation buttons. External links (`mailto:`, `tel:`, `intent:`…) are handed to the system
  apps; web links stay in the app.
- **Edge-to-edge with a safe area.** The status bar and navigation bar are transparent and the
  page background is painted behind them. Web content is inset into the safe area (status bar,
  navigation bar, display cutout, keyboard) so it **never slides under the bars**.
- **Restores where you left off.** On the next launch the app reopens the last URL and scrolls back
  to the previous position (including nested scroll containers inside the page, such as a
  conversation list).
- **Back follows the site's real history.** The WebView's back/forward history is saved to disk and
  restored on launch, so Back always goes to the site's previous page instead of stopping at a
  single "frozen" page from the last session. When history is exhausted, Back goes to the
  **arena.ai homepage** (as the root); only from the homepage does Back close the app.
- **Long-press Back to reload.** Holding the Back button (hardware / 3-button navigation) reloads
  the current page — a manual escape hatch for when a live connection died and the page is stuck
  even though the site did not reconnect on its own. (Gesture navigation has no "hold"; the app
  also reloads automatically on network changes — see below.)
- **Keeps you logged in & keeps the cache.** Cookies, localStorage, IndexedDB and the HTTP cache
  live in the app's private WebView profile and survive restarts. Cookies are `flush()`ed to disk
  when the app leaves the foreground so the session isn't lost.
- **Bars follow the page color.** The app reads the page's real background color
  (`getComputedStyle(body)`) and `theme-color` to paint the status/navigation bar background, and
  flips the bar icon color (light/dark) for readability, adapting to the page's light/dark theme.
- **Friendly offline page, in the device's language.** When the connection drops, the app retries
  a few times and then shows a "No connection" page right inside the WebView; its text comes from
  Android string resources and automatically follows the device's system language (English by
  default, Vietnamese included; add more by adding a `values-xx/strings.xml`). It reloads
  automatically when the network comes back.
- **Reconnects like Chrome — but only when the connection really dropped.** The app watches the
  system's actual connectivity (not the app's own, which Android can also throttle just from being
  backgrounded) and reloads the page after a genuine loss-then-recovery, so the site reconnects on
  its own instead of being left dead or stuck on its own error screen. Simply switching to another
  app and back no longer triggers a reload on its own.
- **External links open in Chrome.** Any link pointing outside arena.ai is handed to Chrome (or the
  default browser) instead of opening in the app. **Sign-in** pages (Google/Apple) stay inside the
  WebView so the login session is kept in the app — see "Sign-in" below.
- **Follows the system dark/light mode.** The theme sets `isLightTheme` per day/night so the WebView
  reports the correct `prefers-color-scheme`; arena.ai switches its light/dark UI accordingly, and
  the status/navigation bar colors follow, matching the system setting.
- **Stays logged in after long backgrounding.** Accepts third-party cookies, flushes cookies when
  the UI is hidden (`onTrimMemory`), and mirrors `sessionStorage` into `localStorage` so the session
  survives when the OS reclaims the WebView process while the app sits in the background.

## Build requirements

- **JDK 17+** (tested with JDK 25).
- **Android SDK** with `compileSdk 36` and the matching build-tools (`ANDROID_HOME` or
  `local.properties` pointing to the SDK).
- Network access on first build so Gradle can download dependencies and the Gradle distribution.

## Build

Use the bundled Gradle wrapper:

```bash
./gradlew :app:assembleDebug
```

The debug APK is written to:

```
app/build/outputs/apk/debug/app-debug.apk
```

Install it on a connected device/emulator:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

> The debug APK uses `applicationId` `ai.arena.app.debug` (`.debug` suffix) so it can be installed
> alongside the release build. The release build uses `ai.arena.app`.

### Signed release build

Signing configuration lives in a `.env` file at the project root (`.env` is `.gitignore`d and
**must not be committed**):

```dotenv
APP_ID=ai.arena.app
APP_VERSION_CODE=1
APP_VERSION_NAME=1.0.0

KEYSTORE_FILE=release.jks          # relative to the project root, or an absolute path
KEYSTORE_PASSWORD=change-me
KEY_ALIAS=arena
KEY_PASSWORD=change-me
```

Then build:

```bash
./gradlew :app:assembleRelease
```

The signed APK is written to `app/build/outputs/apk/release/app-release.apk`. Verify the signature:

```bash
$ANDROID_HOME/build-tools/37.0.0/apksigner verify --print-certs \
    app/build/outputs/apk/release/app-release.apk
```

> **Keep `release.jks` and its passwords safe.** Losing the keystore or its password means you can no
> longer publish updates to devices that already installed the app (Android refuses updates signed
> with a different key). The current keystore is RSA 4096-bit, PKCS12, valid for 10000 days.

Without a `.env`, the release build produces an **unsigned** APK — use the debug build to try it.

## Customization

Open `app/src/main/java/ai/arena/app/MainActivity.kt`:

- **Change the root URL:** the `BASE_URL` constant in the `companion object` (default
  `https://arena.ai/`). Remember to also update `SITE_ORIGINS`, the host filter (`isSiteHost`,
  `Bridge.isSiteUrl`, `AndroidManifest.xml`) if you switch to a different domain.
- **Toggle the Chrome User-Agent spoofing:** the `NORMALIZE_USER_AGENT` constant. Defaults to `true`
  to strip the WebView markers (`; wv`, `Version/4.0`) — many sites block logins when they see a
  WebView user-agent. Set it to `false` to send the original user-agent.
- **Sign-in hosts kept in the app:** edit `AUTH_HOSTS` in `MainActivity.kt`. Every other host (not
  part of arena.ai) opens in Chrome.
- **Disable the sessionStorage mirror:** set `PERSIST_SESSION_STORAGE = false` in
  `InjectedScripts.kt` (on by default; helps avoid being logged out after long backgrounding).
- **Backup rules:** see `app/src/main/res/xml/backup_rules.xml` (Android ≤ 11) and
  `data_extraction_rules.xml` (Android 12+). They are preconfigured to keep cookies/localStorage/
  IndexedDB and SharedPreferences across reinstalls or device moves.

## Architecture

| File | Role |
|------|------|
| `MainActivity.kt` | Edge-to-edge window, inset handling, WebView setup, clients (download, file chooser, camera/mic permissions), session-restore logic, connectivity monitoring. |
| `InjectedScripts.kt` | JavaScript injected into every page at document-start: tracks scroll/URL/theme and the scroll-position restore algorithm. |
| `Bridge.kt` | Host side of the small JS ↔ app protocol (validates input, only accepts the arena.ai origin). |
| `SessionStore.kt` | Stores the last URL and per-URL scroll positions (SharedPreferences, debounced writes). |
| `CssColor.kt` | CSS color parser (hex/rgb/rgba/hsl…) used to color the bars. |
| `OfflinePage.kt` | The "no connection" HTML page shown inside the WebView. |

**Why a padded container for insets?** The app uses
`WindowCompat.setDecorFitsSystemWindows(window, false)` on API ≥ 30 and pads the container that
holds the WebView itself based on `WindowInsetsCompat` (system bars + display cutout + IME). This is
more reliable than padding the WebView directly. On API 24–29 the app uses the classic "fit system
windows" mode (keyboard insets are unreliable when edge-to-edge on older Android), which also
provides the safe area.

**Scroll restore** works by having the injected JS report `window.scrollY` plus up to two nested
scroll containers (identified by a CSS selector + ratio) on every scroll. On relaunch the host calls
`window.__arena.restore(...)`; that function retries for ~4 seconds until the (usually
asynchronously rendered) content is tall enough to scroll to the right spot. Restoring stops as soon
as the user touches or scrolls.

## Known limitations

- **Cloudflare:** arena.ai is protected by Cloudflare. On a real device a Cloudflare challenge may
  appear and usually resolves itself after the JavaScript challenge. The app does not interfere with
  the page, so its behavior is identical to a browser.
- **Google/OAuth sign-in:** to keep the login session inside the app, the Google/Apple sign-in pages
  (`accounts.google.com`, `consent.google.com`, `myaccount.google.com`, `appleid.apple.com`…) are
  **kept inside the WebView** instead of being handed to Chrome — because a session created in Chrome
  is **not** shared with the app. However, Google sometimes still blocks sign-in inside an "embedded
  browser" (showing "This browser or app may not be secure"). If that happens, use email/password
  sign-in if the site supports it. The app normalizes the User-Agent to look like Chrome to reduce
  being blocked. (The sign-in host list is `AUTH_HOSTS` in `MainActivity.kt`.)
- The app has **not been run on a real device/emulator** in the current build environment (no system
  image available); the build and manifest configuration have been verified automatically.
- This is an unofficial wrapper — it may break whenever the website changes, and it is not supported
  by Arena.ai.

## License / disclaimer

This project merely packages the public website arena.ai for personal use. The launcher icon is
taken from arena.ai's `apple-touch-icon`. All trademarks and content belong to their respective
owners. This project is unofficial and not affiliated with Arena.ai.
