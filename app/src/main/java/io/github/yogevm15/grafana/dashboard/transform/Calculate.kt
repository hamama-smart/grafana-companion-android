package io.github.yogevm15.grafana.dashboard.transform

import io.github.yogevm15.grafana.assistant.engine.ValueFormat
import io.github.yogevm15.grafana.assistant.engine.arr
import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.assistant.engine.str
import io.github.yogevm15.grafana.assistant.engine.strings
import io.github.yogevm15.grafana.dashboard.field.calcName
import io.github.yogevm15.grafana.dashboard.field.reduce
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt
import org.json.JSONObject

// Transformations that calculate new fields from others.

/** Makes the values of the new field, or null when the frame has nothing to calculate with. */
private typealias Calculation = (Frame) -> List<Any?>?

internal fun TransformRun.calculateField(input: List<Frame>, options: JSONObject): List<Frame> {
    val mode = options.text("mode") ?: "reduceRow"
    val isTimeSeries = options.opt("timeSeries") != false
    val alias = options.text("alias")
    val replace = options.optBoolean("replaceFields")
    val right = options.obj("binary")?.opt("right").let { if (it is JSONObject) it.opt("fixed") else it }
    val isWithConstant = mode == "binary" && right != null && right != JSONObject.NULL && asNumber(right) != null
    val data = if (isTimeSeries && !isWithConstant) ensureColumns(input) else input

    fun Frame.with(field: Field, vararg before: Field?) = copy(fields = if (replace) listOfNotNull(*before, field) else fields + field)
    if (mode == "index") {
        val isPercent = options.obj("index")?.optBoolean("asPercentile") == true
        return data.map { frame ->
            val values = columnOf(frame.rows) { if (isPercent) it.toDouble() / frame.rows else it.toDouble() }
            frame.with(Field(alias ?: "Row", FieldType.NUMBER, values, config = FieldConfig(unit = if (isPercent) "percentunit" else null)))
        }
    }

    val name: String
    val calculate: Calculation
    when (mode) {
        "reduceRow" -> {
            val o = options.obj("reduce") ?: JSONObject()
            val reducer = o.text("reducer") ?: "sum"
            name = calcName(reducer)
            calculate = reduceRow(data, o, reducer)
        }
        "cumulativeFunctions" -> {
            val o = options.obj("cumulative") ?: JSONObject()
            val reducer = o.text("reducer") ?: "sum"
            name = "cumulative $reducer${inBrackets(o.text("field"))}"
            calculate = cumulative(data, o.text("field"), reducer)
        }
        "windowFunctions" -> {
            val o = options.obj("window") ?: JSONObject()
            val reducer = o.text("reducer") ?: "mean"
            name = "${o.text("windowAlignment") ?: "trailing"} moving $reducer${inBrackets(o.text("field"))}"
            calculate = window(data, o, reducer)
        }
        "unary" -> {
            val o = options.obj("unary") ?: JSONObject()
            val operator = o.text("operator") ?: "abs"
            name = operator + inBrackets(o.text("fieldName"))
            calculate = unary(data, o.text("fieldName").orEmpty(), operator)
        }
        "binary" -> {
            val o = options.obj("binary") ?: JSONObject()
            val names = data.flatMap { frame -> frame.fields.map { it.name } }.toSet()
            val a = Operand.of(o.opt("left"), names)
            val b = Operand.of(o.opt("right"), names)
            val operator = o.text("operator") ?: "+"
            if (a.matcher == "byType") return calculateEach(data, a, operator, b, isTimeSeries, replace)
            // A variable that's left in it isn't fit to be a name.
            name = if (a.text.isEmpty() || b.text.isEmpty() || '$' in a.text || '$' in b.text) "" else "${a.text} $operator ${b.text}"
            calculate = binary(data, a, operator, b)
        }
        "template" -> {
            val o = options.obj("template")
            name = "Template"
            calculate = template(data, o?.text("template") ?: return data, o.opt("decimals").asDouble()?.toInt())
        }
        else -> return data
    }
    return data.mapNotNull { frame ->
        val values = calculate(frame) ?: return@mapNotNull if (replace) null else frame
        val field = if (mode == "template") textField(alias ?: name, values) else fieldOf(alias ?: name, values)
        frame.with(if (alias == null) field else field.copy(config = FieldConfig(displayName = alias)), frame.time.takeIf { isTimeSeries })
    }
}

private fun inBrackets(field: String?) = field?.let { "($it)" }.orEmpty()

private fun TransformRun.reduceRow(data: List<Frame>, options: JSONObject, reducer: String): Calculation {
    val include = options.arr("include")?.strings().orEmpty()
    val match = if (include.isEmpty()) fieldMatch("numeric", null) else byNames(include.toSet())
    val nullIsZero = options.str("nullValueMode") == "null as zero"
    val countsNull = options.str("nullValueMode") != "connected"
    return { frame ->
        val columns = frame.fields.filter { match(it, frame, data) }
        val type = columns.map { it.type }.distinct().singleOrNull() ?: FieldType.OTHER
        // Here, unlike in all other places, nothing counts too.
        if (reducer == "count" && countsNull) columnOf(frame.rows) { columns.size.toDouble() } else columnOf(frame.rows) { row ->
            reduce(Field("", type, columnOf(columns.size) { columns[it].values.getOrNull(row) ?: if (nullIsZero) 0.0 else null }), reducer)
        }
    }
}

/** The field to calculate with: the named one, or the first with numbers. */
private fun TransformRun.source(data: List<Frame>, field: String?): (Frame) -> Field? {
    val match = if (field == null) fieldMatch("numeric", null) else byNames(setOf(field))
    return { frame -> frame.fields.firstOrNull { match(it, frame, data) } }
}

private fun TransformRun.cumulative(data: List<Frame>, field: String?, reducer: String): Calculation {
    require(reducer == "sum" || reducer == "mean") { "Unsupported reducer: $reducer" }
    val source = source(data, field)
    return { frame ->
        source(frame)?.let {
            var total = 0.0
            columnOf(frame.rows) { row ->
                total += it.numbers.getOrNull(row)?.takeIf(Double::isFinite) ?: 0.0
                if (reducer == "sum") total else total / (row + 1)
            }
        }
    }
}

private fun TransformRun.window(data: List<Frame>, options: JSONObject, reducer: String): Calculation {
    val size = options.opt("windowSize").asDouble() ?: 0.1
    require(size > 0) { "Window size must be larger than 0" }
    require(reducer == "mean" || reducer == "stdDev" || reducer == "variance") { "Unsupported reducer: $reducer" }
    val isPercent = options.str("windowSizeMode") != "fixed"
    val isCentered = options.str("windowAlignment") == "centered"
    val source = source(data, options.text("field"))
    return { frame ->
        source(frame)?.let { field ->
            val rows = frame.rows
            val window = ceil(size * if (isPercent) rows else 1).coerceAtMost(2.0 * rows).toInt().coerceAtLeast(1)
            val numbers = field.numbers
            // Sums up to each row make every window the difference of two, and the middle keeps them small.
            val middle = numbers.filter { it.isFinite() }.let { if (it.isEmpty()) 0.0 else it.average() }
            val counts = IntArray(rows + 1)
            val sums = DoubleArray(rows + 1)
            val squares = DoubleArray(rows + 1)
            for (row in 0 until rows) {
                val value = numbers.getOrNull(row)?.takeIf { it.isFinite() }?.minus(middle)
                counts[row + 1] = counts[row] + if (value == null) 0 else 1
                sums[row + 1] = sums[row] + (value ?: 0.0)
                squares[row + 1] = squares[row] + (value ?: 0.0).pow(2)
            }
            columnOf(rows) { row ->
                val start = (row - if (isCentered) window / 2 else window - 1).coerceAtLeast(0)
                val end = (row + 1 + if (isCentered) (window + 1) / 2 - 1 else 0).coerceAtMost(rows)
                val count = counts[end] - counts[start]
                val mean = (sums[end] - sums[start]) / count
                val variance = ((squares[end] - squares[start]) / count - mean * mean).coerceAtLeast(0.0)
                when {
                    count == 0 -> 0.0
                    reducer == "mean" -> mean + middle
                    reducer == "variance" -> variance
                    else -> sqrt(variance)
                }
            }
        }
    }
}

/** A number to calculate with. As in JavaScript nothing is 0, but what's only missing after a join stays missing. */
private fun TransformRun.operand(field: Field, row: Int): Double? =
    if (isGap(field, row)) null else field.values.getOrNull(row).let { if (it == null) 0.0 else asNumber(it) }

private fun TransformRun.unary(data: List<Frame>, fieldName: String, operator: String): Calculation {
    val operation: (Double, total: Double) -> Double = when (operator) {
        "abs" -> { x, _ -> abs(x) }
        "exp" -> { x, _ -> exp(x) }
        "ln" -> { x, _ -> ln(x) }
        "round" -> { x, _ -> floor(x + 0.5) }
        "floor" -> { x, _ -> floor(x) }
        "ceil" -> { x, _ -> ceil(x) }
        "percent" -> { x, total -> x / if (total == 0.0) 1.0 else total }
        else -> return { null }
    }
    return { frame ->
        frame.fields.lastOrNull { it.type == FieldType.NUMBER && name(it, frame, data) == fieldName }?.takeIf { it.size > 0 }?.let { field ->
            val total = field.numbers.sumOf { if (it.isFinite()) it else 0.0 }
            columnOf(field.size) { row -> operand(field, row)?.let { operation(it, total) } }
        }
    }
}

/** One side of a calculation: a field or a number. */
private class Operand(val matcher: String?, val text: String, val number: Double?) {
    companion object {
        fun of(json: Any?, names: Set<String>): Operand {
            if (json is JSONObject) {
                val matcher = json.obj("matcher")
                val fixed = json.text("fixed")
                val text = matcher?.text("options") ?: fixed.orEmpty()
                return Operand(matcher?.text("id"), text, (fixed ?: matcher?.text("options"))?.toNumber())
            }
            // Before Grafana 11 it was only the text.
            val text = json?.takeIf { it != JSONObject.NULL }?.let(::jsText).orEmpty()
            return Operand(if (text.toNumber() == null || text in names) "byName" else null, text, text.toNumber())
        }
    }
}

/** The numbers of an operand in a frame, or null when it has no such field. */
private fun TransformRun.numbersOf(operand: Operand, frame: Frame, data: List<Frame>): ((Int) -> Double?)? {
    val field = if (operand.matcher == "byName") frame.fields.firstOrNull { name(it, frame, data) == operand.text } else null
    return if (field != null) { row -> operand(field, row) } else operand.number?.let { number -> { number } }
}

private fun operation(operator: String): ((Double, Double) -> Double)? = when (operator) {
    "+" -> Double::plus
    "-" -> Double::minus
    "*" -> Double::times
    "/" -> Double::div
    else -> null
}

private fun TransformRun.binary(data: List<Frame>, left: Operand, operator: String, right: Operand): Calculation {
    val operation = operation(operator) ?: return { null }
    return { frame ->
        val a = numbersOf(left, frame, data)
        val b = numbersOf(right, frame, data)
        if (a == null || b == null) null else columnOf(frame.rows) { row -> a(row)?.let { x -> b(row)?.let { y -> operation(x, y) } } }
    }
}

/** A new field for each field of a type. */
private fun TransformRun.calculateEach(
    data: List<Frame>, left: Operand, operator: String, right: Operand, isTimeSeries: Boolean, replace: Boolean,
): List<Frame> {
    val type = typeNamed(left.text)
    val operation = operation(operator) ?: return data
    return data.mapNotNull { frame ->
        val b = numbersOf(right, frame, data) ?: return@mapNotNull if (replace) null else frame
        val time = frame.time.takeIf { isTimeSeries }
        val fields = listOfNotNull(time) + frame.fields.flatMap { field ->
            val calculated = if (field.type != type) null else {
                val values = columnOf(field.size) { row -> operand(field, row)?.let { x -> b(row)?.let { y -> operation(x, y) } } }
                Field("${field.name} $operator ${right.text}", FieldType.NUMBER, values, field.labels, field.config)
            }
            listOfNotNull(field.takeIf { !replace && it !== time }, calculated)
        }
        if (replace && fields.all { it === time }) null else frame.copy(fields = fields)
    }
}

private val FIELD_REFERENCE = Regex("""\$\{__data\.fields(?:\.(\w+)|\["((?:[^"\\]|\\.)*)"]|\['((?:[^'\\]|\\.)*)'])\}""")

/** Fills the values of a row into a text such as "${__data.fields.host}: ${__data.fields["CPU use"]}". */
private fun TransformRun.template(data: List<Frame>, template: String, decimals: Int?): Calculation {
    val texts = ArrayList<String>()
    val references = ArrayList<String>()
    var end = 0
    for (match in FIELD_REFERENCE.findAll(template)) {
        texts += template.substring(end, match.range.first)
        references += match.groupValues.drop(1).first { it.isNotEmpty() }.replace(Regex("""\\(.)"""), "$1")
        end = match.range.last + 1
    }
    texts += template.substring(end)
    val times = MomentFormat(MomentFormat.DEFAULT, env.zone)
    return { frame ->
        val fields = references.map { wanted ->
            frame.fields.firstOrNull { name(it, frame, data) == wanted } ?: frame.fields.firstOrNull { it.name == wanted }
        }
        val formats = fields.map { ValueFormat(it?.config?.unit, decimals ?: it?.config?.decimals) }
        fun show(value: Any?, i: Int): String = when {
            value == null -> ""
            fields[i]?.type == FieldType.TIME && value is Long -> times.format(value)
            value is Double -> formats[i].format(value)
            else -> jsText(value)
        }
        if (references.isNotEmpty() && fields.all { it == null }) null else columnOf(frame.rows) { row ->
            buildString {
                texts.forEachIndexed { i, text ->
                    append(text)
                    if (i < fields.size) append(show(fields[i]?.values?.getOrNull(row), i))
                }
            }
        }
    }
}

private val DEGREES = listOf("Quadratic", "Cubic", "Quartic", "Quintic", "Sextic", "Septic", "Octic", "Nonic", "Decic")

/** Adds a frame with the line that fits the data best. */
internal fun TransformRun.regression(data: List<Frame>, options: JSONObject): List<Frame> {
    val isPolynomial = options.str("modelType") == "polynomial"
    val degree = if (isPolynomial) (options.opt("degree").asDouble()?.toInt() ?: 2).coerceIn(1, 10) else 1
    val count = (options.opt("predictionCount").asDouble()?.toInt() ?: 100).coerceIn(2, 10_000)
    val matchX = byNames(setOf(options.text("xFieldName") ?: return data))
    val matchY = byNames(setOf(options.text("yFieldName") ?: return data))
    val frame = data.firstOrNull { frame -> frame.fields.any { matchY(it, frame, data) } } ?: return data
    val y = frame.fields.first { matchY(it, frame, data) }
    val x = requireNotNull(frame.fields.firstOrNull { matchX(it, frame, data) }) { "X and Y fields must be part of the same frame" }

    val rows = (0 until minOf(x.size, y.size)).filter { x.numbers[it].isFinite() && y.numbers[it].isFinite() }.ifEmpty { return data }
    val from = x.numbers.filter { it.isFinite() }.min()
    val to = x.numbers.filter { it.isFinite() }.max()
    // Powers of milliseconds would be too large to be exact.
    val half = ((to - from) / 2).takeIf { it > 0 } ?: 1.0
    fun scaled(value: Double) = (value - from) / half - 1
    val factors = leastSquares(DoubleArray(rows.size) { scaled(x.numbers[rows[it]]) }, DoubleArray(rows.size) { y.numbers[rows[it]] }, degree)
    val points = DoubleArray(count) { if (it == count - 1) to else from + (to - from) * it / (count - 1) }

    val model = if (isPolynomial) "${DEGREES.getOrElse(degree - 2) { "Linear" }} polynomial regression" else "Linear regression"
    val name = name(y, frame, data)
    fun predicted(x: Double) = factors.foldRight(0.0) { factor, sum -> sum * scaled(x) + factor }
    val line = Field(
        "$name predicted", FieldType.NUMBER, columnOf(count) { predicted(points[it]) },
        config = FieldConfig(displayNameFromDS = if (name == "Value") model else "$model $name"),
    )
    return data + Frame(model, fields = listOf(Field(x.name, x.type, columnOf(count) { points[it].fit(x.type) }), line))
}

/** The factors of the polynomial closest to the points, the constant first. */
internal fun leastSquares(x: DoubleArray, y: DoubleArray, degree: Int): DoubleArray {
    // More unknowns than points have no single answer.
    val size = minOf(degree, x.distinct().size - 1) + 1
    val matrix = Array(size) { DoubleArray(size + 1) }
    val powers = DoubleArray(size)
    for (i in x.indices) {
        powers[0] = 1.0
        for (p in 1 until size) powers[p] = powers[p - 1] * x[i]
        for (r in 0 until size) {
            for (c in 0 until size) matrix[r][c] += powers[r] * powers[c]
            matrix[r][size] += powers[r] * y[i]
        }
    }
    for (step in 0 until size) {
        val best = (step until size).maxBy { abs(matrix[it][step]) }
        matrix[step] = matrix[best].also { matrix[best] = matrix[step] }
        for (r in 0 until size) {
            if (r == step || matrix[step][step] == 0.0) continue
            val factor = matrix[r][step] / matrix[step][step]
            for (c in step..size) matrix[r][c] -= factor * matrix[step][c]
        }
    }
    return DoubleArray(size) { if (matrix[it][it] == 0.0) 0.0 else matrix[it][size] / matrix[it][it] }
}
