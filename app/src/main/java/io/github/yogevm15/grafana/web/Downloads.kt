package io.github.yogevm15.grafana.web

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.data.SessionHttp
import io.github.yogevm15.grafana.ui.Notice
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject

/** Saves files from Grafana's pages to the phone's Downloads folder. */
class Downloads(
    context: Context,
    private val scope: CoroutineScope,
    private val http: SessionHttp,
    private val notify: (Notice) -> Unit,
) {
    private val context = context.applicationContext
    private val transfers = mutableMapOf<String, Channel<String>>()

    /** A file the page built itself, arriving in pieces. See [PageScripts.CATCH_DOWNLOADS]. */
    fun onPageMessage(text: String) {
        val message = try {
            JSONObject(text)
        } catch (_: JSONException) {
            return
        }
        val id = message.optString("id")
        when (message.optString("op")) {
            "start" -> {
                if (transfers.size >= MAX_TRANSFERS || message.optLong("size") > MAX_SIZE) return failed()
                val pieces = Channel<String>(Channel.UNLIMITED)
                transfers[id] = pieces
                save(message.optString("name"), message.optString("type").substringBefore(';')) { out ->
                    try {
                        var size = 0L
                        for (piece in pieces) {
                            val bytes = Base64.decode(piece, Base64.DEFAULT)
                            size += bytes.size
                            if (size > MAX_SIZE) throw IOException("Too large")
                            out.write(bytes)
                        }
                    } finally {
                        // After a failure the page may still send the rest.
                        pieces.cancel()
                    }
                }
            }
            "data" -> transfers[id]?.trySend(message.optString("data"))
            "end" -> transfers.remove(id)?.close()
            "error" -> transfers.remove(id)?.close(IOException("The page could not read the file")) ?: failed()
        }
    }

    /** A file served by Grafana. */
    fun fromServer(baseUrl: HttpUrl, url: String, contentDisposition: String?, mimeType: String?) {
        val name = URLUtil.guessFileName(url, contentDisposition, mimeType)
        save(name, mimeType.orEmpty()) { out ->
            http.open(baseUrl, Request.Builder().url(url.toHttpUrl()).build()).use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                response.body.byteStream().copyTo(out)
            }
        }
    }

    fun fromDataUrl(url: String) {
        val header = url.substringAfter("data:").substringBefore(',')
        val mimeType = header.substringBefore(';')
        save("", mimeType) { out ->
            val content = Uri.decode(url.substringAfter(','))
            out.write(if (header.endsWith(";base64")) Base64.decode(content, Base64.DEFAULT) else content.encodeToByteArray())
        }
    }

    private fun save(name: String, mimeType: String, write: suspend (OutputStream) -> Unit) {
        val type = mimeType.ifBlank { "application/octet-stream" }
        val fileName = safeName(name, type)
        scope.launch {
            // Written to a private file first, so that Downloads never shows half a file.
            var temporary: File? = null
            try {
                val file = withContext(Dispatchers.IO) { File.createTempFile("download", null, context.cacheDir) }
                temporary = file
                val uri = withContext(Dispatchers.IO) {
                    file.outputStream().buffered().use { write(it) }
                    file.inputStream().use { publish(fileName, type, it) }
                }
                notify(Notice(R.string.notice_saved, listOf(fileName), Notice.Action(R.string.action_open) { open(uri, type) }))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                failed()
            } finally {
                temporary?.delete()
            }
        }
    }

    private fun publish(name: String, type: String, content: InputStream): Uri {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, type)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("No storage")
            try {
                (resolver.openOutputStream(uri) ?: throw IOException("No storage")).use { content.copyTo(it) }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            return uri
        }
        // Before Android 10 the shared folder needs a permission. The system's Downloads app lists this one just the same.
        val folder = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: throw IOException("No storage")
        val file = freeFile(folder, name)
        file.outputStream().use { content.copyTo(it) }
        val manager = context.getSystemService(DownloadManager::class.java)
        @Suppress("DEPRECATION")
        val id = manager.addCompletedDownload(file.name, file.name, true, type, file.path, file.length().coerceAtLeast(1), true)
        return manager.getUriForDownloadedFile(id) ?: throw IOException("No storage")
    }

    private fun open(uri: Uri, type: String) {
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(view)
        } catch (_: ActivityNotFoundException) {
            notify(Notice(R.string.notice_no_app))
        }
    }

    private fun failed() = notify(Notice(R.string.notice_download_failed))

    companion object {
        private const val MAX_TRANSFERS = 8
        private const val MAX_SIZE = 500L * 1024 * 1024

        /** A plain file name with an extension, whatever the page asked for. */
        internal fun safeName(name: String, mimeType: String): String {
            val clean = name.replace(Regex("[\\p{Cntrl}/\\\\:*?\"<>|]"), "_").trim().trimStart('.').takeLast(120)
                .ifBlank { "grafana" }
            if (Regex(".*\\.[A-Za-z0-9]{1,8}").matches(clean)) return clean
            val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: return clean
            return "$clean.$extension"
        }

        private fun freeFile(folder: File, name: String): File {
            val base = name.substringBeforeLast('.')
            val extension = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
            return generateSequence(0) { it + 1 }
                .map { File(folder, if (it == 0) name else "$base ($it)$extension") }
                .first { !it.exists() }
        }
    }
}
