# Grafana Companion (Android)

> Unofficial. Not affiliated with or endorsed by Grafana Labs.

Native Android companion app for self-hosted Grafana instances, with built-in support for the [Grafana Assistant BYOK](https://github.com/yogevm15/grafana-assistant-byok) plugin (`grafana-assistant-app`).

## Why this app

The official Grafana Mobile app requires Grafana Cloud and IRM, and renders dashboards/panels in an embedded WebView. This app connects **directly** to your self-hosted Grafana server (no custom gateway, no patched APK, no Cloud credentials):

- **Sign in:** Embedded Grafana `/login` WebView so passwords, MFA, SSO, and CSRF work natively, sharing the `grafana_session` cookie with OkHttp API calls.
- **Session rotation:** Automatically handles Grafana 13's `401 session.token.rotate` response via `POST /api/user/auth-tokens/rotate`.
- **Home & Browse:** Native Home (starred + recently opened), search, folder filters, and dashboard star/unstar syncing.
- **Dashboards:** Renders Grafana dashboards (`/d/{uid}?kiosk&theme=...`) in WebView — the same rendering approach as the official app — with a native toolbar (Back through panel history, Star, **✦ Ask Assistant**, kiosk toggle, Refresh, Open in browser).
- **Assistant:** Dedicated **Assistant** tab opening `/a/grafana-assistant-app/chat` directly, plus an **✦ Ask Assistant** button on dashboards. Embedding the plugin page preserves full parity with `grafana-assistant-byok` (MCP tools over Grafana Live, live dashboard editing, screenshots, personal & org rules, model picker, context meter, and chat history in WebView `localStorage`).

## Security defaults

- HTTPS required for all remote servers; HTTP is allowed only for `localhost`, `127.0.0.1`, and `10.0.2.2` (see `network_security_config.xml`).
- `android:allowBackup="false"`.
- WebView disables file/content access and third-party cookies; non-same-origin links open in the system browser (only `http`/`https`).
- No passwords are stored by the app and no JavaScript bridges expose native credentials.

## Build & test

Requires a full JDK (17+, e.g. JDK 25), Android SDK (`platforms/android-36`), and Gradle.

```bash
export JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64
export ANDROID_HOME=$HOME/Android/Sdk
./gradlew testDebugUnitTest assembleDebug
```

Install on a connected device or emulator:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Local dev testing with `grafana-assistant-dev`

To test against a local Grafana running on port `3000`:

```bash
adb reverse tcp:3000 tcp:3000
```

Then enter `http://127.0.0.1:3000` in the app's server URL screen.
