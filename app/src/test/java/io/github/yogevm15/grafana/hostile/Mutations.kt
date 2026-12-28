package io.github.yogevm15.grafana.hostile

import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Real answers with something wrong in them: cut off, other types, nothing where something should be, huge numbers. The same ones on every run. */
internal class Mutations(seed: Int) {
    private val random = Random(seed)

    /** [json] with one to four values changed. */
    fun of(json: JSONObject): JSONObject = JSONObject(json.toString()).also { copy -> repeat(random.nextInt(1, 5)) { change(copy) } }

    /** Any text, with a piece missing, doubled or replaced. */
    fun of(text: String): String {
        if (text.isEmpty()) return text
        val from = random.nextInt(text.length)
        val to = (from + random.nextInt(1, 40)).coerceAtMost(text.length)
        return when (random.nextInt(5)) {
            0 -> text.take(from)
            1 -> text.removeRange(from, to)
            2 -> text.take(to) + text.substring(from)
            3 -> text.replaceRange(from, to, ODD_TEXTS.random(random))
            else -> text.replaceRange(from, from + 1, "\"'<>{}[]()\\/%&=:;,.-0\u0000\uD83D".random(random).toString())
        }
    }

    fun of(bytes: ByteArray): ByteArray = when (random.nextInt(3)) {
        0 -> bytes.copyOf(random.nextInt(bytes.size))
        else -> bytes.copyOf().also { copy -> repeat(random.nextInt(1, 6)) { copy[random.nextInt(copy.size)] = random.nextInt().toByte() } }
    }

    private fun change(root: JSONObject) {
        // Any place is as likely as any other, however deep.
        val places = ArrayList<Pair<Any, Any>>()
        fun walk(at: Any?) {
            when (at) {
                is JSONObject -> at.keys().forEach { places += at to it; walk(at.opt(it)) }
                is JSONArray -> for (i in 0 until at.length()) { places += at to i; walk(at.opt(i)) }
            }
        }
        walk(root)
        if (places.isEmpty()) return
        val (parent, key) = places.random(random)
        if (parent is JSONObject) {
            if (random.nextInt(5) == 0) parent.remove(key as String) else parent.put(key as String, odd(parent.opt(key)))
        } else {
            (parent as JSONArray).put(key as Int, odd(parent.opt(key)))
        }
    }

    private fun odd(old: Any?): Any = when (random.nextInt(8)) {
        0 -> JSONObject.NULL
        1 -> ODD_TEXTS.random(random)
        2, 3 -> ODD_NUMBERS.random(random)
        4 -> JSONArray().also { list -> repeat(random.nextInt(3)) { list.put(old ?: 1) } }
        5 -> JSONObject().also { it.put("value", old ?: 1) }
        6 -> random.nextBoolean()
        else -> if (old is Number) (-old.toDouble() * 1e6).coerceIn(-1e300, 1e300) else if (old is String) of(old) else JSONArray()
    }

    private companion object {
        val ODD_NUMBERS = listOf<Number>(0, -1, 1, 2, 0.5, 1e308, -1e308, 5e-324, Int.MAX_VALUE, Int.MIN_VALUE, Long.MAX_VALUE, Long.MIN_VALUE, 1e15, 100_000)
        val ODD_TEXTS = listOf(
            "", " ", "null", "NaN", "-1", "1e999", "0x", "true", "\$", "\${", "\${a:", "[[a]]", "{{", "{{a", "/", "/(/", "/a/g", "(", "[", "%", "%s", "\u0000", "\uD800",
            "٣٤", "שלום", "\u202E", "now", "now-", "2026-99-99", "a".repeat(1000), "- ".repeat(500), "#", "#12", "rgb(", "javascript:alert(1)", "data:,", "http://", "//", "..",
        )
    }
}

/** Runs [read] on its own thread, as big as those of the app. Says what went wrong, or null. [isExpected] is what the callers deal with. */
internal fun trouble(isExpected: (Throwable) -> Boolean = { it is JSONException }, read: () -> Any?): String? {
    val thread = Executors.newSingleThreadExecutor { Thread(null, it, "hostile", 1024 * 1024).apply { isDaemon = true } }
    return try {
        thread.submit(read).get(10, TimeUnit.SECONDS)
        null
    } catch (e: ExecutionException) {
        val cause = e.cause!!
        if (isExpected(cause)) null else "$cause\n" + cause.stackTrace.filter { "yogevm15" in it.className }.take(6).joinToString("\n") { "    at $it" }
    } catch (_: TimeoutException) {
        "hangs"
    } finally {
        thread.shutdownNow()
    }
}
