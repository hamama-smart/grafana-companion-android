package io.github.yogevm15.grafana.web

import org.json.JSONObject

/** The small scripts run in Grafana's pages. */
internal object PageScripts {
    const val DOWNLOAD_CHANNEL = "companionDownloads"

    /** Moves Grafana's single-page app to another address of the same page, without a reload or a history entry. */
    fun moveTo(url: String): String = """
        (function (url) {
          history.replaceState(history.state, '', url);
          window.dispatchEvent(new PopStateEvent('popstate', { state: history.state }));
        })(${JSONObject.quote(url)})
    """.trimIndent()

    fun replacePage(url: String): String = "location.replace(${JSONObject.quote(url)})"

    /** Runs the dashboard's queries again. Returns false when the page isn't a dashboard that can do so. */
    val REFRESH_DASHBOARD = """
        (function () {
          try {
            var scene = window.__grafanaSceneContext;
            var range = scene && scene.state && scene.state.${'$'}timeRange;
            if (range && range.onRefresh) { range.onRefresh(); return true; }
          } catch (e) {}
          var button = document.querySelector('[data-testid="data-testid RefreshPicker run button"]');
          if (button) { button.click(); return true; }
          return false;
        })()
    """.trimIndent()

    /** Sets how often the dashboard reloads its data, "" for never. Returns false when it can't be set this way. */
    fun setAutoRefresh(interval: String): String = """
        (function (interval) {
          try {
            window.__grafanaSceneContext.state.controls.state.refreshPicker.onIntervalChanged(interval);
            return true;
          } catch (e) { return false; }
        })(${JSONObject.quote(interval)})
    """.trimIndent()

    /**
     * Hides Grafana's time and refresh controls while its menu is hidden, because the
     * app has its own. They have to stay in the page: they run the automatic refresh.
     */
    val HIDE_TIME_CONTROLS = """
        (function () {
          var css = '.main-view--chrome-hidden [data-testid="data-testid dashboard controls"] ' +
            'div:has(> div > [data-testid="data-testid TimePicker Open Button"])' +
            ':has([data-testid="data-testid RefreshPicker run button"]) { display: none !important; }';
          function add() {
            var style = document.createElement('style');
            style.textContent = css;
            document.documentElement.appendChild(style);
          }
          if (document.documentElement) add(); else document.addEventListener('DOMContentLoaded', add);
        })();
    """.trimIndent()

    /**
     * Grafana builds its exports in the page and saves them through a link with a
     * `download` attribute and a blob: address, which a WebView can't download.
     * This hands the content and the file name to the app instead.
     */
    val CATCH_DOWNLOADS = """
        (function () {
          var channel = window.$DOWNLOAD_CHANNEL;
          if (!channel || window.top !== window) return;
          var CHUNK = 262144, blobs = new Map(), nextId = 1;
          var create = URL.createObjectURL;
          URL.createObjectURL = function (object) {
            var url = create.call(URL, object);
            if (object instanceof Blob) {
              blobs.set(url, object);
              setTimeout(function () { blobs.delete(url); }, 60000);
            }
            return url;
          };
          function post(message) { channel.postMessage(JSON.stringify(message)); }
          function base64(blob) {
            return new Promise(function (resolve, reject) {
              var reader = new FileReader();
              reader.onload = function () { resolve(String(reader.result).split(',')[1] || ''); };
              reader.onerror = function () { reject(reader.error); };
              reader.readAsDataURL(blob);
            });
          }
          async function send(url, name) {
            var id = String(nextId++) + '-' + Date.now();
            try {
              var blob = blobs.get(url) || await (await fetch(url)).blob();
              post({ op: 'start', id: id, name: name, type: blob.type, size: blob.size });
              for (var at = 0; at < blob.size; at += CHUNK) {
                post({ op: 'data', id: id, data: await base64(blob.slice(at, at + CHUNK)) });
              }
              post({ op: 'end', id: id });
            } catch (e) {
              post({ op: 'error', id: id });
            }
          }
          function take(link) {
            if (!link || !link.hasAttribute('download') || !/^(blob|data):/.test(link.href)) return false;
            send(link.href, link.getAttribute('download') || '');
            return true;
          }
          var proto = HTMLAnchorElement.prototype, click = proto.click, dispatch = proto.dispatchEvent;
          proto.click = function () { if (!take(this)) click.call(this); };
          proto.dispatchEvent = function (event) {
            return event.type === 'click' && !this.isConnected && take(this) ? true : dispatch.call(this, event);
          };
          document.addEventListener('click', function (event) {
            var link = event.target && event.target.closest && event.target.closest('a[download]');
            if (take(link)) event.preventDefault();
          }, true);
        })();
    """.trimIndent()
}
