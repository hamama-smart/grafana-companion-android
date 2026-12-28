# Changelog

## Unreleased

- Dashboards are now drawn by the app itself instead of on a web page: made for a phone, in the app's colors, and loading only what is on the screen.
- All of Grafana's own panels, from time series and tables to maps, canvases, node graphs, traces and flame graphs, and popular ones of other plugins, with thresholds, value mappings, overrides, transformations, links and annotations.
- Variables, filters, repeated panels, rows, tabs, automatic grids and conditions work as on the web, in dashboards of every format up to Grafana 13.
- Zoom into a chart and back, step through time, look at one panel in full screen, and open its queries in Explore.
- Links between dashboards stay in the app. Also those on other pages, such as Explore, lead to the native dashboard.
- Live streaming data, comparison with earlier times, and exemplars.
- Alert rules have screens of their own: what needs attention first, search and filters, and silencing. Links to them open there, and at home a firing alert leads to its rule.
- Signing in is native too: a form for username and password that works with password managers and says clearly what went wrong, a button for each single sign-on service, a mail for a forgotten password, and a reminder to change the first password of a new server. Single sign-on itself stays on the provider's page.
- "Open Grafana's page" shows the web version inside the app, for editing and for other plugins' panels.
- Home also shows what fires in rules of data sources such as Prometheus, Mimir and Loki, and only says that nothing fires when it knows.
- Times follow the time zone and the first day of the week set in Grafana.
- A dashboard loads again when you come back to it after more than five minutes, so that old numbers never look like new ones.
- One slow data source no longer holds up the rest of the app, and very large answers get a message instead of ending it.
- The server address and names of dashboards no longer move to a new phone with Android's backup.
- Signing in works on phones with an outdated WebView, such as a fresh Android 8.
- Stars, and rules of data sources, work on Grafana 8 too.
- Fixed a crash when a text in the assistant's message field was tapped twice, and when a server lists a model twice.

## 1.0.0

The first release.

- Home with alerts, starred and recent dashboards; browsing with search, tags and folders.
- Dashboards with a native time range picker, refresh, stars and full screen.
- A native assistant: streaming answers, interactive charts, chats, rules, a model picker, and answers that go on in the background.
- Material You design in light and dark, in English and Hebrew.
