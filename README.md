# Grafana Companion for Android

A native Android app for your own Grafana server, with an AI assistant that answers questions about your data.

> Unofficial. Not made by or affiliated with Grafana Labs.

It talks directly to your Grafana: no Grafana Cloud, no gateway in between, no tracking. Android 8 or newer; English and Hebrew.

## What it does

- **Home:** firing alerts, starred and recent dashboards, and a box to ask the assistant.
- **Browse:** search dashboards, filter by tag or star, go through folders. What was loaded before also shows offline.
- **Dashboards:** drawn natively, made for a phone: charts you can touch and zoom, variables, time range, auto refresh, tabs and rows, one panel in full screen. See [below](#dashboards).
- **Alert rules:** what needs attention first, then all rules by folder, with Grafana's search words, filters and silences. Those of Prometheus, Mimir and Loki too.
- **Assistant:** ask in your own words, by typing or speaking. It searches your dashboards, queries your data sources, and draws charts you can enlarge and read point by point. An answer goes on when you leave the app, and a notification tells you when it's ready.
- **Material You:** colors from your wallpaper, light and dark, tablets and landscape, large text.

## Dashboards

The app draws dashboards itself, without a web page. It reads dashboards of every format, from old ones to those with tabs and automatic grids of Grafana 13, and looks like the web version where it counts: the same data, units, colors, thresholds, value mappings, overrides, legends, links, annotations and transformations.

| | Drawn by the app |
|---|---|
| Over time | Time series, Trend, Candlestick, State timeline, Status history, Heatmap |
| Values | Stat, Gauge, Bar gauge, Bar chart, Pie chart, Histogram, XY chart, Table |
| Text and lists | Text, Logs, Logs table, Dashboard list, Alert list, Annotations list, News |
| Maps, drawings and graphs | Geomap, Canvas, Node graph |
| Traces and profiles | Traces, Flame graph |
| Live | Live streaming data in all of these, and the Live panel |
| Popular panels of other plugins | Polystat, Clock, Status panel, Business Text, Treemap, Gantt, Hourly heatmap, Diagram (flowcharts), Bubble chart, Word cloud, Pareto chart, Dynamic image, Boom Table, TrackMap. D3 Gauge, Datatable, Business Table, Statusmap, Worldmap, Traffic lights, Scatter and some more are shown as one of the panels above |

Old panel types, such as Graph and Singlestat, are shown as what replaced them.

**Data sources:** every one that Grafana's server can query, such as Prometheus, Loki, InfluxDB, Elasticsearch, PostgreSQL, MySQL, CloudWatch and most plugins, also mixed and with expressions. The few that only run inside of Grafana's web page say so on the panel.

**Grafana's own page** opens inside the app for the rest: for panels of other plugins, above all those that run scripts of their own (Business Charts, Plotly, HTML graphics…), for editing, for snapshots, and whenever you choose *Open Grafana's page* in the menu. Explore and all other pages, such as contact points, are Grafana's own too.

**Maps** come from where the dashboard says. Grafana's default map, CARTO, only works with a key these days; without one, the app draws a map of its own from OpenStreetMap's data. As on the web, whoever provides the map sees which part of the world is looked at, but nothing about your Grafana.

Only what is on the screen is loaded, and nothing while the app is in the background. A dashboard that refreshes by itself catches up when you come back, and any other loads again after more than five minutes, unless its time range is fixed.

## The assistant

It needs the [Assistant BYOK](https://github.com/hamama-smart/grafana-assistant-byok) plugin 1.5 or newer on your Grafana, with an AI provider key set up there. The key stays on the server. Models, rules and monthly limits are the same as on the web; chats are kept on the phone.

The assistant in the app reads and explains. To build or edit a dashboard, it offers the plugin's web version, which opens in the app.

## Security

- You type your username and password into the app's own form. The app sends them only to your server, over the connection you chose, and forgets the password right after. It stores only Grafana's session cookie. If you want your password saved, use your password manager: the form works with it.
- Single sign-on (Google, GitHub, Okta, Keycloak, SAML…) stays on the provider's own page, which opens inside the app, with its address above it. So does two-factor sign-in there, and any sign-in page in front of your Grafana. The app doesn't read what you type on those pages.
- Plain `http://` is refused for addresses on the internet and allowed on private networks, only after a warning.
- Certificates from your own authority work once it's installed on the phone.
- Links that lead away from your Grafana open in the browser.
- Nothing is included in Android's backups. Signing out can also delete the chats on the phone.

## Build

You need JDK 17 or newer and the Android SDK (platform 37.1).

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The unit tests also draw every screen, into `app/build/screenshots` and `app/build/assistant-screens`.

### Device test

`e2e/device_test.py` uses the installed app like a person would, against a real Grafana with sample data and a scripted AI provider. GitHub Actions runs it on an emulator for every push, with the minified build. On your own computer:

```bash
git clone https://github.com/hamama-smart/grafana-assistant-byok ../plugin
e2e/server.sh ../plugin/dev/mock-provider.mjs
pip install uiautomator2
adb reverse tcp:3000 tcp:3000
python3 e2e/device_test.py shots
```
