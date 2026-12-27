package io.github.yogevm15.grafana.dashboard.transform

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.text
import java.util.regex.Pattern
import org.json.JSONArray
import org.json.JSONObject

/** Makes fields of what's written in the values of another, such as JSON or "level=info". */
internal fun TransformRun.extractFields(data: List<Frame>, options: JSONObject): List<Frame> {
    val sourceName = options.text("source") ?: return data
    val format = options.text("format") ?: "auto"
    val parse = parserOf(format, options)
    val paths = options.arr("jsonPaths").takeIf { format == "json" }?.objects().orEmpty().mapNotNull { json ->
        json.text("path")?.let { path -> (json.text("alias") ?: path) to stepsOf(path) }
    }
    // What can't be read has none of the paths, instead of being skipped.
    val nothing = if (paths.isEmpty()) null else JSONObject()
    return data.map { frame ->
        fun find(name: String) = frame.fields.firstOrNull { it.name == name || name(it, frame) == name }
        val source = find(sourceName) ?: return@map frame
        val columns = LinkedHashMap<String, Array<Any?>>()
        source.values.forEachIndexed { row, value ->
            val parsed = (if (value is String) parse(value) ?: nothing else value) ?: return@forEachIndexed
            fun put(name: String, cell: Any?) {
                val column = columns[name] ?: arrayOfNulls<Any?>(source.size).also {
                    checkSize(source.size.toLong(), columns.size + 1)
                    columns[name] = it
                }
                column[row] = cell.takeIf { it != JSONObject.NULL }
            }
            if (paths.isEmpty()) entriesOf(parsed, ::put) else paths.forEach { (name, steps) -> put(name, get(parsed, steps) ?: "Not Found") }
        }

        val time = if (options.optBoolean("keepTime")) find("Time") ?: find("time") else null
        val kept = if (options.optBoolean("replace")) emptyList() else frame.fields
        val taken = (kept + listOfNotNull(time)).mapTo(HashSet()) { it.name }
        val fields = columns.map { (name, values) ->
            var unique = name
            var n = 1
            while (!taken.add(unique)) unique = "$name ${n++}"
            val type = when (values.firstOrNull { it != null }) {
                is Number -> FieldType.NUMBER
                is String -> FieldType.STRING
                is Boolean -> FieldType.BOOLEAN
                else -> FieldType.OTHER
            }
            Field(unique, type, columnOf(values.size) { values[it].fit(type) })
        }
        frame.copy(fields = kept + listOfNotNull(time) + fields)
    }
}

private inline fun entriesOf(value: Any, put: (String, Any?) -> Unit) {
    when (value) {
        is JSONObject -> value.keys().forEach { put(it, value.opt(it)) }
        is JSONArray -> for (i in 0 until value.length()) put("$i", value.opt(i))
        is Map<*, *> -> value.forEach { (name, cell) -> put(name as String, cell) }
    }
}

private val STEP = Regex("""\[\s*(?:"([^"]*)"|'([^']*)'|([^\]]*))\s*]|[^.\[\]]+""")

/** The parts of a path such as `[8].data["a.b"].value`. */
private fun stepsOf(path: String): List<String> = STEP.findAll(path).map { step ->
    if (step.value.startsWith("[")) step.groupValues.drop(1).firstOrNull { it.isNotEmpty() }.orEmpty() else step.value
}.toList()

private fun get(value: Any, steps: List<String>): Any? = steps.fold(value as Any?) { at, step ->
    when (at) {
        is JSONObject -> at.opt(step)
        is JSONArray -> if (step == "length") at.length() else step.toIntOrNull()?.takeIf { it >= 0 }?.let(at::opt)
        else -> null
    }.takeIf { it != JSONObject.NULL }
}

private fun parserOf(format: String, options: JSONObject): (String) -> Any? = when (format) {
    "json" -> ::parseJson
    "kvp" -> ::keyValuePairs
    // Pairs can be found in anything, so nothing else is tried.
    "auto" -> { text -> parseJson(text) ?: keyValuePairs(text) }
    "delimiter" -> {
        val delimiter = options.text("delimiter")?.let { Regex("\\s*" + Regex.escape(it) + "\\s*") } ?: Regex("\\s*,\\s*");
        { text -> text.trim().split(delimiter).associateWith { 1.0 } }
    }
    "regexp" -> groupsOf(options.text("regExp"))
    else -> throw IllegalArgumentException("Unknown format: $format")
}

private val GROUP = Regex("""\(\?<([^>=!][^>]*)>""")

private fun groupsOf(text: String?): (String) -> Any? {
    val written = text?.takeIf { it.startsWith("/") }.orEmpty().ifEmpty { "/(?<NewField>.*)/" }
    val names = GROUP.findAll(written).map { it.groupValues[1] }.toList()
    // Java's group names can't have a "_", so they're only numbered here.
    var renamed = GROUP.replace(written) { "(?<g${names.indexOf(it.groupValues[1])}>" }
    names.forEachIndexed { i, name -> renamed = renamed.replace("\\k<$name>", "\\k<g$i>") }
    val pattern: Pattern = requireNotNull(jsPattern(renamed)) { "Not a pattern: $text" }
    return { value ->
        val matcher = pattern.matcher(value)
        if (matcher.find()) names.indices.associate { names[it] to matcher.group("g$it") } else null
    }
}

/** Looks for a=b and c: "d e" in a line. A word without a value gets an empty one. */
internal fun keyValuePairs(line: String): Map<String, String> {
    val pairs = LinkedHashMap<String, String>()
    val word = StringBuilder()
    var key = ""
    var quote = '\u0000'
    fun take() = word.toString().also { word.clear() }
    var i = 0
    while (i < line.length) {
        var c = line[i]
        if (quote != '\u0000' && c == quote) {
            quote = '\u0000'
            c = line.getOrNull(++i) ?: break
        }
        if (c == '\\' || quote != '\u0000') {
            if (c == '\\') line.getOrNull(++i)?.let(word::append) else word.append(c)
            i++
            continue
        }
        when (c) {
            ':', '=' -> if (word.isNotEmpty()) {
                if (key.isNotEmpty()) pairs[key] = ""
                key = take()
            }
            '"', '\'', ' ', '\t', '\r', '\n', ',', ';', '&', '{', '}' -> {
                if (c == '"' || c == '\'') quote = c
                if (word.isNotEmpty()) {
                    val isSeparator = c == ',' || c == ';' || c == '&' || c == '{' || c == '}'
                    when {
                        key.isNotEmpty() -> {
                            pairs[key] = take()
                            key = ""
                        }
                        isSeparator -> key = take()
                        else -> pairs[take()] = ""
                    }
                }
            }
            else -> {
                word.append(c)
                if (i == line.lastIndex && key.isEmpty()) pairs[take()] = ""
            }
        }
        i++
    }
    if (key.isNotEmpty()) pairs[key] = word.toString()
    return pairs
}
