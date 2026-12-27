package io.github.yogevm15.grafana.dashboard.transform

import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.objects
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import java.text.Collator
import java.util.Locale
import kotlin.math.abs
import org.json.JSONObject

// Transformations that pick, order and rename what is there: fields, frames and rows.

internal fun TransformRun.organize(data: List<Frame>, options: JSONObject): List<Frame> {
    val include = options.obj("includeByName")?.let { named(it) }
    val exclude = options.obj("excludeByName")?.let { named(it) }
    return rename(order(filterFields(data, include, exclude), options), options)
}

private fun TransformRun.named(isChosen: JSONObject): FieldMatch? =
    isChosen.keys().asSequence().filter { isChosen.optBoolean(it) }.toSet().takeIf { it.isNotEmpty() }?.let { byNames(it) }

internal fun TransformRun.order(data: List<Frame>, options: JSONObject): List<Frame> {
    if (options.str("orderByMode") == "auto") return orderAutomatically(data, options)
    val places = options.obj("indexByName")?.takeIf { it.length() > 0 } ?: return data
    return data.map { frame ->
        val order = frame.fields.sortedBy { (places.opt(name(it, frame, data)) as? Number)?.toInt() ?: Int.MAX_VALUE }
        if (order == frame.fields) frame else frame.copy(fields = order)
    }
}

private fun TransformRun.orderAutomatically(data: List<Frame>, options: JSONObject): List<Frame> {
    val rules = options.arr("orderBy")?.objects().orEmpty()
    val natural = NaturalOrder()
    return data.map { frame ->
        val time = frame.time
        val compare = Comparator<Field> { a, b ->
            when {
                a === time -> if (b === time) 0 else -1
                b === time -> 1
                else -> rules.firstNotNullOfOrNull { rule ->
                    val label = rule.str("name").orEmpty().takeIf { rule.str("type") == "label" }
                    fun key(field: Field) = if (label != null) field.labels[label].orEmpty() else name(field, frame, data)
                    natural.compare(key(a), key(b)).takeIf { it != 0 }?.let { if (rule.optBoolean("desc")) -it else it }
                } ?: 0
            }
        }
        frame.copy(fields = frame.fields.sortedWith(compare))
    }
}

/** "disk 2" before "Disk 10". */
private class NaturalOrder : Comparator<String> {
    private val letters: Collator = Collator.getInstance(Locale.ENGLISH).apply { strength = Collator.PRIMARY }
    private val parts = HashMap<String, List<String>>()

    override fun compare(a: String, b: String): Int {
        val x = parts.getOrPut(a) { PART.findAll(a).map { it.value }.toList() }
        val y = parts.getOrPut(b) { PART.findAll(b).map { it.value }.toList() }
        for (i in 0 until minOf(x.size, y.size)) {
            val areNumbers = x[i][0].isDigit() && y[i][0].isDigit()
            val order = if (areNumbers) x[i].toBigInteger().compareTo(y[i].toBigInteger()) else letters.compare(x[i], y[i])
            if (order != 0) return order
        }
        return x.size - y.size
    }

    private companion object {
        val PART = Regex("[0-9]+|[^0-9]+")
    }
}

internal fun TransformRun.rename(data: List<Frame>, options: JSONObject): List<Frame> {
    val names = options.obj("renameByName")?.takeIf { it.length() > 0 } ?: return data
    return renameEach(data) { names.text(it) }
}

internal fun TransformRun.renameByRegex(data: List<Frame>, options: JSONObject): List<Frame> {
    val regex = options.text("regex") ?: "(.*)"
    val pattern = jsPattern(regex) ?: throw IllegalArgumentException("Not a pattern: $regex")
    val by = options.opt("renamePattern")?.toString() ?: "$1"
    return renameEach(data) { name -> if (pattern.matcher(name).find()) jsReplace(name, pattern, by, isGlobalPattern(regex)) else null }
}

private fun TransformRun.renameEach(data: List<Frame>, newName: (String) -> String?): List<Frame> = data.map { frame ->
    var isChanged = false
    val fields = frame.fields.map { field ->
        val name = newName(name(field, frame)) ?: return@map field
        isChanged = true
        field.copy(config = field.config.copy(displayName = name)).keepGaps(field)
    }
    if (isChanged) frame.copy(fields = fields) else frame
}

internal fun TransformRun.filterFieldsByName(data: List<Frame>, options: JSONObject): List<Frame> {
    val byVariable = options.optBoolean("byVariable")
    fun match(key: String): FieldMatch? {
        val side = options.obj(key) ?: return null
        if (byVariable) side.text("variable")?.let { return byNames(it.removeSurrounding("{", "}").split(',').toSet()) }
        val names = side.arr("names")?.strings().orEmpty()
        val pattern = side.text("pattern")
        return when {
            pattern != null -> fieldMatch("byRegexpOrNames", side)
            names.isNotEmpty() -> byNames(names.toSet())
            else -> null
        }
    }
    return filterFields(data, match("include"), match("exclude"))
}

internal fun TransformRun.filterFields(data: List<Frame>, options: JSONObject): List<Frame> =
    filterFields(data, options.obj("include")?.let { fieldMatch(it) }, options.obj("exclude")?.let { fieldMatch(it) })

private fun filterFields(data: List<Frame>, include: FieldMatch?, exclude: FieldMatch?): List<Frame> {
    if (include == null && exclude == null) return data
    return data.mapNotNull { frame ->
        val fields = frame.fields.filter { exclude?.invoke(it, frame, data) != true && include?.invoke(it, frame, data) != false }
        when (fields.size) {
            0 -> null
            frame.fields.size -> frame
            else -> frame.copy(fields = fields)
        }
    }
}

internal fun filterFrames(data: List<Frame>, options: JSONObject): List<Frame> {
    fun match(key: String) = options.obj(key)?.let { frameMatch(it.text("id").orEmpty(), it.opt("options")) }
    return filterFrames(data, match("include"), match("exclude"))
}

internal fun filterByRefId(data: List<Frame>, options: JSONObject): List<Frame> =
    filterFrames(data, options.text("include")?.let { frameMatch("byRefId", it) }, options.text("exclude")?.let { frameMatch("byRefId", it) })

private fun filterFrames(data: List<Frame>, include: ((Frame) -> Boolean)?, exclude: ((Frame) -> Boolean)?): List<Frame> =
    data.filter { exclude?.invoke(it) != true && include?.invoke(it) != false }

// Rows

/** A frame with only these rows, in this order. */
internal fun TransformRun.pick(frame: Frame, rows: IntArray): Frame =
    if (rows.size == frame.rows && rows.indices.all { rows[it] == it }) frame
    else frame.copy(fields = frame.fields.map { it.copy(values = it.values.pick(rows)).keepName(it) })

internal fun TransformRun.filterByValue(data: List<Frame>, options: JSONObject): List<Frame> {
    val filters = options.arr("filters")?.objects().orEmpty().ifEmpty { return data }
    val isInclude = options.str("type") != "exclude"
    val matchAll = options.str("match") == "all"
    val matches = filters.map { valueMatch(it.obj("config")) }
    return data.map { frame ->
        val fields = filters.map { filter ->
            val identity = filter.obj("field")
            if (identity == null) {
                frame.fields.lastOrNull { name(it, frame, data) == filter.text("fieldName").orEmpty() }
            } else {
                val json = identity.obj("labels") ?: JSONObject()
                val labels = json.keys().asSequence().associateWith { json.opt(it)?.toString().orEmpty() }
                frame.fields.firstOrNull { it.name == identity.text("name") && it.labels == labels }
            }
        }
        val rows = Rows(frame.rows.coerceAtLeast(1))
        for (row in 0 until frame.rows) {
            fun isMatch(i: Int) = fields[i]?.let { matches[i](it, row) } == true
            val isMatch = if (matchAll) filters.indices.all(::isMatch) else filters.indices.any(::isMatch)
            if (isMatch == isInclude) rows.add(row)
        }
        pick(frame, rows.toArray())
    }
}

internal fun TransformRun.sortBy(data: List<Frame>, options: JSONObject): List<Frame> {
    val sort = options.arr("sort")?.objects().orEmpty().ifEmpty { return data }
    return data.map { frame ->
        sortRows(
            frame,
            sort.mapNotNull { rule ->
                val index = (rule.opt("index") as? Number)?.toInt()
                val field = if (index == null) frame.fields.firstOrNull { name(it, frame) == rule.text("field") } else frame.fields.getOrNull(index)
                field?.let { it to rule.optBoolean("desc") }
            },
        )
    }
}

/** Sorts by the first field, and by the next ones where that one is the same. */
internal fun TransformRun.sortRows(frame: Frame, by: List<Pair<Field, Boolean>>): Frame {
    val comparable = by.filter { (field, _) -> field.type != FieldType.OTHER && field.type != FieldType.FRAMES }
    // Rows of anything else can only be turned around.
    if (comparable.isEmpty()) {
        val isDescending = by.firstOrNull()?.second == true
        return if (isDescending) pick(frame, IntArray(frame.rows) { frame.rows - 1 - it }) else frame
    }
    val order = comparable.map { (field, isDescending) -> rowOrder(field).let { if (isDescending) it.reversed() else it } }
        .reduce { a, b -> a.then(b) }
    return pick(frame, (0 until frame.rows).sortedWith(order).toIntArray())
}

private fun rowOrder(field: Field): Comparator<Int> = when (field.type) {
    FieldType.NUMBER -> {
        // Nothing counts as 0, as in Grafana.
        val numbers = DoubleArray(field.size) { if (field.values[it] == null) 0.0 else field.numbers[it] }
        Comparator { a, b -> numbers.at(a).compareTo(numbers.at(b)) }
    }
    FieldType.TIME -> Comparator { a, b -> field.times.at(a).compareTo(field.times.at(b)) }
    FieldType.BOOLEAN -> Comparator { a, b -> (field.values.getOrNull(b) == true).compareTo(field.values.getOrNull(a) == true) }
    else -> {
        val collator = Collator.getInstance(Locale.ENGLISH).apply { strength = Collator.PRIMARY }
        val keys = field.values.map { value -> (value as? String)?.takeIf { it.isNotEmpty() }?.let(collator::getCollationKey) }
        Comparator { a, b ->
            val x = keys.getOrNull(a)
            val y = keys.getOrNull(b)
            if (x == null || y == null) (x == null).compareTo(y == null) else x.compareTo(y)
        }
    }
}

private fun DoubleArray.at(i: Int) = if (i < size) this[i] else 0.0
private fun LongArray.at(i: Int) = if (i < size) this[i] else 0L

internal fun TransformRun.limit(data: List<Frame>, options: JSONObject): List<Frame> {
    val limit = options.opt("limitField").asDouble()?.toInt() ?: 10
    val count = abs(limit)
    return data.map { frame ->
        val start = if (limit < 0) (frame.rows - count).coerceAtLeast(0) else 0
        if (frame.rows <= count) frame else pick(frame, IntArray(count) { start + it })
    }
}
