package io.github.yogevm15.grafana.assistant.net

import io.github.yogevm15.grafana.assistant.engine.AssistantTurn
import io.github.yogevm15.grafana.assistant.engine.ChatMessage
import io.github.yogevm15.grafana.assistant.engine.Rule
import io.github.yogevm15.grafana.assistant.engine.TurnBuilder
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.double
import io.github.yogevm15.grafana.assistant.engine.int
import io.github.yogevm15.grafana.assistant.engine.long
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.parseObject
import io.github.yogevm15.grafana.assistant.engine.parseRules
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.assistant.engine.toJson
import io.github.yogevm15.grafana.assistant.engine.toJsonArray
import io.github.yogevm15.grafana.data.GrafanaSession
import io.github.yogevm15.grafana.data.UnauthorizedException
import io.github.yogevm15.grafana.data.text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import kotlin.random.Random

const val PLUGIN_ID = "grafana-assistant-app"
private const val BASE = "api/plugins/$PLUGIN_ID/resources"

data class ModelOption(
    val id: String,
    val label: String,
    val reasoning: Boolean = false,
    /** Accepts images, so it can look at rendered panels. */
    val vision: Boolean = false,
    val contextLength: Int? = null,
    val defaultContext: Int? = null,
    /** Dollars per million tokens; null when nobody knows, both 0 when it's free. */
    val promptPrice: Double? = null,
    val completionPrice: Double? = null,
    /** One of the admin's recommended models. */
    val recommended: Boolean = false,
) {
    /** The context size to use: the user's choice or the default, within the model's window. */
    fun contextSize(chosen: Int?): Int {
        val length = contextLength ?: 65536
        return minOf(chosen ?: defaultContext ?: minOf(length, 128000), length)
    }
}

data class AssistantConfig(
    val configured: Boolean,
    /** The recommended models, then the others known so far (see [ModelCatalog]). */
    val models: List<ModelOption>,
    val defaultModel: String,
    val efforts: List<String>,
    val defaultEffort: String,
    val orgRules: List<Rule>,
    val isAdmin: Boolean,
) {
    fun model(id: String?): ModelOption? = models.firstOrNull { it.id == id }

    fun with(catalog: ModelCatalog?): AssistantConfig {
        // What the configuration says is newer than the list.
        val recommended = models.filter { it.recommended }.distinctBy { it.id }
        val ids = recommended.mapTo(HashSet()) { it.id }
        return copy(models = recommended + catalog?.models.orEmpty().filter { ids.add(it.id) }.map { it.copy(recommended = false) })
    }
}

/** Every model the provider offers. [error] says why some are missing. */
data class ModelCatalog(val models: List<ModelOption>, val error: String? = null)

/** What the user used this month and may use, in dollars. */
data class MonthlyUsage(
    /** Null: no limit. 0: no access. */
    val limit: Double?,
    val used: Double,
    val tokens: Long,
    val resetsAt: Instant?,
) {
    val reached: Boolean get() = limit != null && used >= limit

    /** Share of the limit used; 100 only once it's reached. */
    val percent: Int get() = if (limit == null) 0 else if (reached) 100 else (used / limit * 100).toInt()
    val near: Boolean get() = percent >= NEAR_LIMIT
}

/** From this share of the limit on, the user is told. */
private const val NEAR_LIMIT = 80

private fun modelFrom(m: JSONObject, recommended: Boolean): ModelOption? {
    val id = m.str("id") ?: return null
    return ModelOption(
        id,
        m.str("label")?.ifEmpty { null } ?: id,
        m.optBoolean("reasoning"),
        m.optBoolean("vision"),
        m.int("contextLength")?.takeIf { it > 0 },
        m.int("defaultContext")?.takeIf { it > 0 },
        m.double("promptPrice"),
        m.double("completionPrice"),
        recommended,
    )
}

/** This Grafana doesn't have the assistant plugin (or it's turned off). */
class PluginMissingException : Exception("The assistant plugin isn't installed on this Grafana.")

/** Grafana could not be reached. */
class OfflineException(cause: Throwable? = null) : IOException("Grafana can't be reached.", cause)

/** The connection broke while an answer was coming in. */
class LostConnectionException(cause: Throwable? = null) :
    IOException("The connection to the model was lost before the answer was finished.", cause)

/** The provider or the backend refused a request; the message is meant for people. */
class ProviderException(
    message: String,
    val status: Int,
    val transient: Boolean = false,
    val retryAfterMs: Long = 0,
    /** Set when the backend itself refused: [USAGE_LIMIT], [UNKNOWN_COST] or [USAGE_BUSY]. */
    val code: String? = null,
) : Exception(message)

/** The user's monthly limit is reached. */
const val USAGE_LIMIT = "usage_limit"

/** The user has a limit, and nobody knows what the model costs. */
const val UNKNOWN_COST = "unknown_cost"

/** The user has a limit and too many answers running; unlike the others it passes by itself. */
const val USAGE_BUSY = "usage_busy"

data class RetryInfo(val attempt: Int, val delayMs: Long, val status: Int, val code: String? = null)

class CompletionRequest(
    val model: String?,
    val effort: String?,
    val messages: List<ChatMessage>,
    val tools: JSONArray? = null,
    val maxTokens: Int? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .putOpt("model", model)
        .putOpt("effort", effort)
        .put("messages", messages.toJsonArray { it.toJson() })
        .putOpt("tools", tools?.takeIf { it.length() > 0 })
        .putOpt("max_tokens", maxTokens)
}

/** Our plugin's backend: its configuration, and chat completions through the provider it holds the key for. */
class AssistantBackend(
    private val session: () -> GrafanaSession,
    /** Scales the waits between attempts; tests set it to 0. */
    private val backoff: Double = 1.0,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    suspend fun config(): AssistantConfig {
        val res = session().get("$BASE/config")
        if (res.code == 404) throw PluginMissingException()
        val o = parseObject(res.body)
        if (!res.ok || o == null) throw ProviderException(o?.str("error") ?: res.message ?: "Grafana answered ${res.code}.", res.code)
        return AssistantConfig(
            configured = o.optBoolean("configured"),
            models = o.arr("models")?.objects().orEmpty().mapNotNull { modelFrom(it, recommended = true) },
            defaultModel = o.str("defaultModel").orEmpty(),
            efforts = o.arr("efforts")?.strings().orEmpty(),
            defaultEffort = o.str("defaultEffort").orEmpty(),
            orgRules = parseRules(o.opt("orgRules")),
            isAdmin = o.optBoolean("isAdmin"),
        )
    }

    /** All the models the user can pick, often hundreds. Older versions of the plugin only have the recommended ones. */
    suspend fun models(): ModelCatalog {
        val res = session().get("$BASE/models")
        if (res.code == 404) return ModelCatalog(emptyList())
        val o = parseObject(res.body)
        if (!res.ok || o == null) throw ProviderException(o?.str("error") ?: "Grafana answered ${res.code}.", res.code)
        return withContext(Dispatchers.Default) {
            ModelCatalog(o.arr("models")?.objects().orEmpty().mapNotNull { modelFrom(it, it.optBoolean("recommended")) }, o.str("error")?.ifEmpty { null })
        }
    }

    /** The user's own usage this month; null when the plugin is older and doesn't count it. */
    suspend fun usage(): MonthlyUsage? {
        val res = session().get("$BASE/usage")
        if (res.code == 404) return null
        val o = parseObject(res.body)
        if (!res.ok || o == null) throw ProviderException(o?.str("error") ?: "Grafana answered ${res.code}.", res.code)
        return MonthlyUsage(
            limit = o.double("limit"),
            used = o.double("used") ?: return null,
            tokens = o.obj("usage")?.long("tokens") ?: 0,
            resetsAt = o.str("resetsAt")?.let { runCatching { Instant.parse(it) }.getOrNull() },
        )
    }

    /**
     * Streams one completion. Rate limits, outages and an unreachable Grafana
     * are tried again while nothing has arrived yet; [onRetry] says when, and
     * null once it answers.
     */
    suspend fun complete(
        request: CompletionRequest,
        onUpdate: (AssistantTurn) -> Unit,
        onRetry: (RetryInfo?) -> Unit = {},
    ): AssistantTurn {
        var attempt = 1
        while (true) {
            var started = false
            try {
                return streamOnce(request) {
                    if (!started && attempt > 1) onRetry(null)
                    started = true
                    onUpdate(it)
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val provider = e as? ProviderException
                val transient = provider?.transient ?: (e is OfflineException)
                if (started || !transient || attempt >= MAX_ATTEMPTS) throw e
                val wait = 1000L * (1 shl (attempt - 1)) * (0.75 + Random.nextDouble() / 2)
                val delayMs = (maxOf(provider?.retryAfterMs ?: 0, wait.toLong()).coerceAtMost(30_000) * backoff).toLong()
                onRetry(RetryInfo(attempt, delayMs, provider?.status ?: 0, provider?.code))
                delay(delayMs)
                attempt++
            }
        }
    }

    private suspend fun streamOnce(request: CompletionRequest, onUpdate: (AssistantTurn) -> Unit): AssistantTurn {
        val s = session()
        val started = nowMs()
        var opened = false
        var firstToken: Long? = null
        var complete = false
        val builder = TurnBuilder()
        val http = s.request("$BASE/chat/completions")
            .header("Accept", "text/event-stream")
            .post(request.toJson().toBody())
            .build()
        try {
            s.events(http) { response ->
                if (!response.isSuccessful) throw errorFrom(response.code, response.body.text())
                opened = true
            }.collect { events ->
                for (data in events) {
                    if (data == "[DONE]") {
                        complete = true
                        continue
                    }
                    val chunk = parseObject(data) ?: continue
                    chunk.opt("error")?.takeIf { it != JSONObject.NULL }?.let { err ->
                        // What arrived so far is kept before the answer fails.
                        onUpdate(builder.build())
                        val message = (err as? JSONObject)?.str("message") ?: err as? String
                        throw ProviderException(message?.ifEmpty { null } ?: "The model returned an error.", 502)
                    }
                    builder.apply(chunk)
                }
                if (firstToken == null && builder.hasOutput) firstToken = nowMs()
                if (builder.hasOutput) onUpdate(builder.build())
            }
        } catch (e: IOException) {
            throw if (opened) LostConnectionException(e) else OfflineException(e)
        }
        if (!complete && builder.finishReason == null) throw LostConnectionException()
        val turn = builder.build()
        val usage = turn.usage ?: return turn
        return turn.copy(
            usage = usage.copy(
                generationMs = firstToken?.let { nowMs() - it },
                firstTokenMs = firstToken?.let { it - started },
                contextTokens = usage.promptTokens,
            ),
        )
    }

    private companion object {
        const val MAX_ATTEMPTS = 4

        /** Errors that usually pass: rate limits and overload. */
        val TRANSIENT = setOf(408, 429, 500, 502, 503, 504, 520, 522, 524, 529)

        fun errorFrom(code: Int, body: String): Exception {
            val o = parseObject(body)
            if (code == 404 && o?.str("error") == null) return PluginMissingException()
            // Decisions of the backend, worded for the user: shown as they are and never tried again.
            val reason = o?.str("code")
            if (reason == USAGE_LIMIT || reason == UNKNOWN_COST) return ProviderException(o.str("error").orEmpty(), code, code = reason)
            val detail = o?.obj("detail")
            val raw = detail?.obj("error")?.obj("metadata")?.str("raw") ?: detail?.obj("error")?.str("message") ?: detail?.str("message")
            val error = o?.str("error") ?: o?.str("message")
            val message = listOfNotNull(
                error?.trim()?.trimEnd('.')?.ifEmpty { null }?.let { "$it." },
                raw?.ifBlank { null }?.let { "Provider's message: $it" },
            ).joinToString(" ").ifEmpty { "The assistant's backend answered $code." }
            // The backend answers 502 for every provider error and says which one it was. Earlier
            // versions put it only in the text; without either, trying again could repeat a permanent error.
            val status = o?.int("status")
                ?: error?.let { Regex("\\((\\d{3})\\)").find(it)?.groupValues?.get(1)?.toInt() }
                ?: detail?.obj("error")?.int("code")?.takeIf { it in 400..599 }
                ?: code
            val permanent = status == code && code == 503 && error?.contains("API key") == true
            return ProviderException(message, status, status in TRANSIENT && !permanent, ((o?.double("retryAfter") ?: 0.0) * 1000).toLong(), reason)
        }
    }
}

/** Whether an error means the user has to sign in again. */
fun Throwable.isSessionEnd(): Boolean = this is UnauthorizedException
