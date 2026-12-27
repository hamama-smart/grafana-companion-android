package io.github.yogevm15.grafana.dashboard.panels.trace

import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.field.ResolvedLink
import io.github.yogevm15.grafana.dashboard.field.DisplayFrame
import io.github.yogevm15.grafana.dashboard.field.formatNumber
import io.github.yogevm15.grafana.dashboard.field.numberOf
import io.github.yogevm15.grafana.dashboard.field.textOf
import io.github.yogevm15.grafana.dashboard.model.text
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** A piece of work of one service. Times are in ms. */
internal class Span(
    /** In the data. */
    val row: Int,
    val id: String, val parentId: String?, val operation: String, val service: String, val start: Double, val duration: Double, val isError: Boolean,
) {
    val end: Double get() = start + duration
    var depth = 0
        internal set
    /** The index of the span that called it, or -1. */
    var parent = -1
        internal set
    /** Behind the last of all spans below it. */
    var behind = 0
        internal set
}

internal class Service(val name: String, val index: Int, val spans: Int)

/** What happened during a span, or belongs to it. */
internal class Event(val time: Double, val fields: List<Pair<String, String>>)

internal class Reference(val traceId: String?, val spanId: String, val tags: List<Pair<String, String>>)

/** A trace as a tree, written down in the order it's shown: each span is followed by those it called, by time. */
internal class Trace(private val frame: DisplayFrame, val spans: List<Span>, val services: List<Service>) {
    val id: String = cell("traceID", spans[0].row)
    val start: Double = spans.minOf { it.start }
    val end: Double = spans.maxOf { it.end }
    val duration: Double get() = end - start
    val errors: List<Int> = spans.indices.filter { spans[it].isError }
    val depth: Int = spans.maxOf { it.depth }
    /** The one that tells what the trace is about: the first that nothing called, as far as is known. */
    val root: Span = spans.firstOrNull { it.parent < 0 && it.parentId == null } ?: spans[0]
    private val numbers = services.associate { it.name to it.index }

    fun serviceIndex(span: Span): Int = numbers[span.service] ?: 0
    fun hasChildren(index: Int) = spans[index].behind > index + 1
    /** Whether what called it isn't part of the data. */
    fun isLost(span: Span) = span.parent < 0 && span.parentId != null

    private fun value(name: String, row: Int): Any? = frame.fields.firstOrNull { it.field.name == name }?.field?.values?.getOrNull(row)
    fun cell(name: String, row: Int): String = textOf(value(name, row))

    private fun list(name: String, row: Int): JSONArray? = value(name, row).asArray()
    fun tags(span: Span): List<Pair<String, String>> = list("tags", span.row).pairs()
    fun process(span: Span): List<Pair<String, String>> = list("serviceTags", span.row).pairs()
    fun texts(name: String, span: Span): List<String> = list(name, span.row)?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) }.map(::textOf) }.orEmpty()

    fun events(span: Span): List<Event> = list("logs", span.row)?.objects().orEmpty().map { log ->
        val time = numberOf(log.opt("timestamp")).takeIf { it.isFinite() } ?: span.start
        // Grafana's server hands on those of Zipkin in µs.
        Event(if (time > 1e14) time / 1000 else time, listOfNotNull(log.text("name")?.let { "event" to it }) + (log.opt("fields").asArray().pairs()))
    }.sortedBy { it.time }

    fun references(span: Span): List<Reference> = list("references", span.row)?.objects().orEmpty().mapNotNull { r ->
        Reference(r.text("traceID"), r.text("spanID") ?: return@mapNotNull null, r.opt("tags").asArray().pairs())
    }

    fun links(span: Span): List<ResolvedLink> = frame.fields.flatMap { it.links(span.row) }.distinct()

    /** Whether any of the text of a span has all the [words]. */
    fun has(span: Span, words: List<String>): Boolean {
        val short = "${span.operation}\n${span.service}\n${span.id}"
        val left = words.filter { !short.contains(it, ignoreCase = true) }
        if (left.isEmpty()) return true
        val long = listOf("tags", "serviceTags", "logs", "statusMessage", "warnings").joinToString("\n") { textOf(value(it, span.row)) }
        return left.all { long.contains(it, ignoreCase = true) }
    }

    companion object {
        /** Null when there are no spans in it. */
        fun of(frame: DisplayFrame): Trace? {
            fun column(name: String) = frame.fields.firstOrNull { it.field.name == name }?.field
            val ids = column("spanID") ?: return null
            val parents = column("parentSpanID")
            val operations = column("operationName")
            val services = column("serviceName")
            val starts = column("startTime")
            val durations = column("duration")
            val codes = column("statusCode")
            val tags = column("tags")
            fun number(values: List<Any?>?, row: Int) = numberOf(values?.getOrNull(row)).takeIf { it.isFinite() }
            val rows = (0 until frame.rows).filter { textOf(ids.values.getOrNull(it)).isNotEmpty() }
            val earliest = rows.mapNotNull { number(starts?.values, it)?.takeIf { t -> t > 0 } }.minOrNull() ?: 0.0
            val spans = rows.map { row ->
                Span(
                    row, textOf(ids.values[row]), textOf(parents?.values?.getOrNull(row)).takeIf { id -> id.any { it != '0' } },
                    textOf(operations?.values?.getOrNull(row)), textOf(services?.values?.getOrNull(row)),
                    number(starts?.values, row)?.takeIf { it > 0 } ?: earliest, (number(durations?.values, row) ?: 0.0).coerceAtLeast(0.0),
                    isError = number(codes?.values, row) == 2.0 || tags?.values?.getOrNull(row).asArray()?.objects().orEmpty().any(::saysError),
                )
            }
            return if (spans.isEmpty()) null else inOrder(spans).let { sorted ->
                val count = sorted.groupingBy { it.service }.eachCount()
                Trace(frame, sorted, count.entries.mapIndexed { i, (name, spans) -> Service(name, i, spans) })
            }
        }

        private fun saysError(tag: JSONObject) = when (tag.text("key")) {
            "error" -> tag.text("value") != "false"
            "otel.status_code", "status.code" -> tag.text("value").let { it.equals("ERROR", ignoreCase = true) || it == "2" }
            else -> false
        }
    }
}

/** Finds out who called whom, and puts them in the order to show. */
private fun inOrder(spans: List<Span>): List<Span> {
    val byTime = spans.sortedBy { it.start }
    val byId = HashMap<String, MutableList<Int>>()
    byTime.forEachIndexed { i, span -> byId.getOrPut(span.id) { ArrayList(1) } += i }
    val parent = IntArray(byTime.size) { i ->
        val span = byTime[i]
        val same = byId.getValue(span.id)
        // Zipkin lets a caller and the one that is called share a span. The latter belongs below.
        if (same.size > 1 && same[0] != i && byTime[same[0]].service != span.service) return@IntArray same[0]
        val candidates = span.parentId?.takeIf { it != span.id }?.let(byId::get) ?: return@IntArray -1
        candidates.firstOrNull { byTime[it].service == span.service } ?: candidates.last()
    }
    val first = IntArray(byTime.size + 1) { -1 }
    val next = IntArray(byTime.size) { -1 }
    for (i in byTime.indices.reversed()) {
        next[i] = first[parent[i] + 1]
        first[parent[i] + 1] = i
    }
    val sorted = ArrayList<Span>(byTime.size)
    val place = IntArray(byTime.size) { -1 }
    val open = ArrayList<Int>()
    fun walk(from: Int) {
        // First what is waiting next to it, then what is below: the last one in is the next one out.
        open += from
        while (open.isNotEmpty()) {
            val i = open.removeAt(open.lastIndex)
            if (i < 0) {
                byTime[-i - 1].behind = sorted.size
                continue
            }
            if (place[i] >= 0) continue
            place[i] = sorted.size
            val span = byTime[i]
            sorted += span
            span.parent = if (parent[i] >= 0) place[parent[i]] else -1
            span.depth = if (span.parent >= 0) sorted[span.parent].depth + 1 else 0
            open += -i - 1
            val children = ArrayList<Int>()
            var child = first[i + 1]
            while (child >= 0) {
                children += child
                child = next[child]
            }
            for (c in children.indices.reversed()) open += children[c]
        }
    }
    var root = first[0]
    while (root >= 0) {
        walk(root)
        root = next[root]
    }
    // Spans that call each other in a circle have no start.
    for (i in byTime.indices) if (place[i] < 0) walk(i)
    return sorted
}

/**
 * What the trace took its time with: going back from the end, always the call that ended last. For each span, the times it's on that
 * way, as pairs of from and to.
 */
internal fun criticalPath(trace: Trace): Map<Int, List<Double>> {
    class Step(val span: Int, val from: Double, val to: Double, val calls: List<Int>) {
        var now = to
        var next = 0
    }

    val spans = trace.spans
    val root = spans.indexOf(trace.root)
    val children = HashMap<Int, ArrayList<Int>>()
    spans.forEachIndexed { i, span -> if (span.parent >= 0) children.getOrPut(span.parent) { ArrayList() } += i }
    fun step(span: Int, from: Double, to: Double) = Step(span, from, to, children[span].orEmpty().sortedByDescending { spans[it].end })

    val found = HashMap<Int, ArrayList<Double>>()
    fun add(span: Int, from: Double, to: Double) {
        if (to > from) found.getOrPut(span) { ArrayList() } += listOf(from, to)
    }
    val open = arrayListOf(step(root, spans[root].start, spans[root].end))
    while (open.isNotEmpty()) {
        val step = open.last()
        val call = step.calls.getOrNull(step.next++)
        if (call == null) {
            add(step.span, step.from, step.now)
            open.removeAt(open.lastIndex)
            continue
        }
        // Clocks differ, so a call can seem to go beyond its caller.
        val from = spans[call].start.coerceAtLeast(step.from)
        val to = spans[call].end.coerceAtMost(step.to)
        if (to > step.now || to <= from) continue
        add(step.span, to, step.now)
        step.now = from
        open += step(call, from, to)
    }
    return found
}

/** Which spans to show. */
internal class SpanFilter(
    val words: List<String> = emptyList(), val service: String? = null, val onlyErrors: Boolean = false, val onlyPath: Boolean = false,
    /** Set in the dashboard: name, operator and value. */
    val conditions: List<Triple<String, String, String>> = emptyList(),
) {
    val isEmpty: Boolean get() = words.isEmpty() && service == null && !onlyErrors && !onlyPath && conditions.isEmpty()

    fun matches(trace: Trace, index: Int, path: Map<Int, List<Double>>): Boolean {
        val span = trace.spans[index]
        return (service == null || span.service == service) && (!onlyErrors || span.isError) && (!onlyPath || index in path) &&
            conditions.all { (key, operator, value) -> meets(trace, span, key, operator, value) } && (words.isEmpty() || trace.has(span, words))
    }

    private fun meets(trace: Trace, span: Span, key: String, operator: String, value: String): Boolean {
        if (key == "_textSearch_") return trace.has(span, value.split(' ').filter { it.isNotEmpty() })
        if (key == "duration") {
            val wanted = milliseconds(value) ?: return true
            return when (operator) {
                ">" -> span.duration > wanted
                ">=" -> span.duration >= wanted
                "<" -> span.duration < wanted
                "<=" -> span.duration <= wanted
                else -> span.duration == wanted
            }
        }
        val found = when (key) {
            "service.name" -> listOf(span.service)
            "span.name" -> listOf(span.operation)
            "id" -> listOf(span.id)
            "kind" -> listOf(trace.cell("kind", span.row))
            "status" -> listOf(statusName(trace.cell("statusCode", span.row)))
            "status.message" -> listOf(trace.cell("statusMessage", span.row))
            "library.name" -> listOf(trace.cell("instrumentationLibraryName", span.row))
            "library.version" -> listOf(trace.cell("instrumentationLibraryVersion", span.row))
            "trace.state" -> listOf(trace.cell("traceState", span.row))
            else -> (trace.tags(span) + trace.process(span) + trace.events(span).flatMap { it.fields }).filter { it.first == key }.map { it.second }
        }
        val isThere = if ('~' in operator) found.any { it.contains(value) } else value in found
        return isThere != operator.startsWith("!")
    }

    companion object {
        /** The conditions in the options of a panel, also as written before there was a list of them. */
        fun conditions(options: JSONObject?, fill: (String) -> String): List<Triple<String, String, String>> {
            if (options == null) return emptyList()
            fun of(json: JSONObject) = json.text("key")?.let { key -> json.text("value")?.let { Triple(key, json.text("operator") ?: "=", fill(it)) } }
            val now = options.opt("adhocFilters").asArray()?.objects().orEmpty().mapNotNull(::of)
            if (now.isNotEmpty()) return now
            return listOfNotNull(
                options.text("serviceName")?.let { Triple("service.name", options.text("serviceNameOperator") ?: "=", fill(it)) },
                options.text("spanName")?.let { Triple("span.name", options.text("spanNameOperator") ?: "=", fill(it)) },
                options.text("query")?.let { Triple("_textSearch_", "=", fill(it)) },
            ) + options.opt("tags").asArray()?.objects().orEmpty().mapNotNull(::of)
        }
    }
}

private val LENGTH = Regex("""([\d.]+)\s*(ns|us|µs|ms|s|m|h)?""")

private fun milliseconds(text: String): Double? = LENGTH.matchEntire(text.trim())?.destructured?.let { (number, unit) ->
    val factor = when (unit) {
        "ns" -> 1e-6
        "us", "µs" -> 1e-3
        "s" -> 1e3
        "m" -> 6e4
        "h" -> 3.6e6
        else -> 1.0
    }
    number.toDoubleOrNull()?.times(factor)
}

internal fun statusName(code: String): String = when (code) {
    "1" -> "ok"
    "2" -> "error"
    "0" -> "unset"
    else -> code
}

/**
 * The spans to show, in order. Those above a match stay too, so that it's clear where it belongs, unless [onlyMatches]. A search looks into
 * closed ones.
 */
internal fun visibleSpans(trace: Trace, closed: Set<Int>, matches: BooleanArray?, onlyMatches: Boolean): IntArray {
    val spans = trace.spans
    val shown = IntArray(spans.size)
    var count = 0
    if (matches != null) {
        val keep = matches.copyOf()
        // What is below comes later, so going back reaches all above.
        if (!onlyMatches) for (i in keep.indices.reversed()) if (keep[i] && spans[i].parent >= 0) keep[spans[i].parent] = true
        for (i in keep.indices) if (keep[i]) shown[count++] = i
    } else {
        var i = 0
        while (i < spans.size) {
            shown[count++] = i
            i = if (i in closed) spans[i].behind.coerceAtLeast(i + 1) else i + 1
        }
    }
    return shown.copyOf(count)
}

/** Lists come as JSON, or as its text. */
private fun Any?.asArray(): JSONArray? = when (this) {
    is JSONArray -> this
    is String -> if (startsWith("[")) try { JSONArray(this) } catch (_: JSONException) { null } else null
    else -> null
}

private fun JSONArray?.pairs(): List<Pair<String, String>> = this?.objects().orEmpty().mapNotNull { tag ->
    tag.text("key")?.let { it to if (tag.text("value") == null) "" else textOf(tag.opt("value")) }
}

/** A length of time as short as can be: "12.3 µs", "735 ms", "1.23 s". */
internal fun lengthText(ms: Double): String {
    val (value, unit) = if (ms > 0 && ms < 0.001) ms * 1e6 to "ns" else if (ms > 0 && ms < 1) ms * 1000 to "µs" else ms to "ms"
    return formatNumber(value, unit).full
}
