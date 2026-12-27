package io.github.yogevm15.grafana.dashboard.field

import androidx.compose.ui.graphics.Color
import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.FieldColor
import io.github.yogevm15.grafana.dashboard.model.FieldConfig
import io.github.yogevm15.grafana.dashboard.model.FieldConfigSource
import io.github.yogevm15.grafana.dashboard.model.parseColor
import io.github.yogevm15.grafana.dashboard.model.parseLinks
import io.github.yogevm15.grafana.dashboard.model.parseMappings
import io.github.yogevm15.grafana.dashboard.model.ThresholdStep
import io.github.yogevm15.grafana.dashboard.model.parseThresholds
import org.json.JSONArray
import org.json.JSONObject

/** Panels whose palettes only count what can be drawn, and not texts next to it. */
private val COUNTS_NUMBERS = setOf("timeseries", "trend", "candlestick", "barchart", "histogram")

/**
 * Applies the panel's field settings: overrides, units, mappings, thresholds, colors, names and links. What a data source says about
 * a field wins over the panel's defaults, and overrides win over both.
 */
fun processFields(frames: List<Frame>, source: FieldConfigSource, env: FieldEnv): List<DisplayFrame> {
    val names = FieldNames(frames)
    // Settings as they are by now: a rule can go by the name that an earlier one gave.
    var configs: Map<Field, FieldConfig> = emptyMap()
    fun nameNow(field: Field, frame: Frame) = names.of(field, frame, configs[field] ?: field.config)
    val rules = source.overrides.map { rule -> fieldMatcher(rule.matcher) { field, frame, _ -> nameNow(field, frame) } to rule.properties }
    var shared: ValueRange? = null
    var index = 0
    val taken = HashMap<String, Int>()
    return frames.mapIndexed { frameIndex, frame ->
        val origin = FrameOrigin(frame, frameIndex, source, env)
        configs = origin.configs
        val fields = frame.fields.map { field ->
            val scope = DataScope(origin, field, name = { names.of(field, frame, origin.configs[field] ?: field.config) })
            origin.configs[field] = withDefaults(field, source.defaults, scope).withOrderedRange()
            val settings = Settings(origin.configs, field, scope)
            for ((matches, properties) in rules) if (matches(field, frame, frames)) properties.forEach { (id, value) -> settings.set(id, value) }
            val config = complete(field, origin.configs.getValue(field), env)
            origin.configs[field] = config

            val range = if (config.min != null && config.max != null) {
                ValueRange(config.min, config.max).also { if (shared == null) shared = it }
            } else if (field.type != FieldType.NUMBER || config.fieldMinMax == true) {
                rangeOf(field, config)
            } else {
                val all = shared ?: ValueRange { extent(frames) }.also { shared = it }
                if (config.min == null && config.max == null) all else ValueRange { ends(config, all.min, all.max) }
            }
            val title = names.of(field, frame, config)
            val isTime = field.type == FieldType.TIME
            val counts = if (env.panelType in COUNTS_NUMBERS) field.type == FieldType.NUMBER || field.type == FieldType.BOOLEAN else !isTime
            displayField(field, config, FieldOrigin(origin, title, index, range, scope), if (isTime) title else unique(title, taken))
                .also { if (counts) index++ }
        }
        origin.fields = fields
        DisplayFrame(frame, fields)
    }
}

internal fun displayField(field: Field, config: FieldConfig, origin: FieldOrigin, name: String): DisplayField {
    val env = origin.of.env
    val colors = FieldColors(config, field.type, env.isDark, origin.index, origin.title, origin.range)
    return DisplayField(
        field, name, config,
        color = if (field.type == FieldType.TIME) Color.Unspecified else colors.ofSeries(field),
        display = ValueDisplay(field, config, env.zone, colors, origin.range),
        links = if (config.links.isEmpty()) NO_LINKS else { row -> origin.scope.at(row).links(config.links) },
        origin = origin,
    )
}

private val NO_LINKS: (Int) -> List<ResolvedLink> = { emptyList() }

private fun unique(name: String, taken: HashMap<String, Int>): String {
    var n = taken[name] ?: 0
    var unique = name
    if (n > 0) do unique = "$name ${++n}" while (unique in taken)
    taken[name] = maxOf(n, 1)
    if (unique != name) taken[unique] = 1
    return unique
}

/** Where Grafana's thresholds start when a panel has none. */
private val BASE = ThresholdStep(Double.NEGATIVE_INFINITY, "green")

/** What the field's own settings leave open, from [defaults]. */
internal fun withDefaults(field: Field, defaults: FieldConfig, scope: DataScope? = null): FieldConfig {
    val own = field.config
    val isNumber = field.type == FieldType.NUMBER
    fun fill(text: String?) = if (text == null || scope == null) text else scope.fill(text)
    val thresholds = own.thresholds?.let { t ->
        val base = if (defaults.thresholds == null) BASE else defaults.thresholds.takeIf { !it.isPercentage }?.steps?.firstOrNull { it.value == Double.NEGATIVE_INFINITY }
        if (base == null || t.isPercentage || t.steps.any { it.value == Double.NEGATIVE_INFINITY }) t else t.copy(steps = listOf(base) + t.steps)
    }
    return own.copy(
        displayName = own.displayName ?: fill(defaults.displayName),
        description = own.description ?: defaults.description,
        unit = own.unit ?: defaults.unit,
        decimals = own.decimals ?: if (isNumber) defaults.decimals else null,
        min = own.min ?: if (isNumber) defaults.min else null,
        max = own.max ?: if (isNumber) defaults.max else null,
        noValue = own.noValue ?: fill(defaults.noValue),
        mappings = own.mappings.ifEmpty { if (field.type != FieldType.TIME) defaults.mappings else emptyList() },
        thresholds = thresholds ?: defaults.thresholds,
        color = own.color ?: defaults.color,
        links = if (own.links.isEmpty()) defaults.links else own.links + defaults.links,
        custom = merged(own.custom, defaults.custom),
        fieldMinMax = own.fieldMinMax ?: if (isNumber) defaults.fieldMinMax else null,
        nullValueMode = own.nullValueMode ?: defaults.nullValueMode,
    )
}

/** What's in [own], and from [other] what isn't. Neither is changed. */
private fun merged(own: JSONObject, other: JSONObject): JSONObject {
    if (own.length() == 0) return other
    if (other.length() == 0) return own
    val all = copyOf(own)
    for (key in other.keys()) {
        val mine = own.opt(key)
        val theirs = other.get(key)
        if (mine == null || mine == JSONObject.NULL) all.put(key, theirs)
        else if (mine is JSONObject && theirs is JSONObject) all.put(key, merged(mine, theirs))
    }
    return all
}

private fun copyOf(json: JSONObject) = JSONObject().also { copy -> for (key in json.keys()) copy.put(key, json.get(key)) }

/** What a field has when nothing says otherwise. */
private fun complete(field: Field, config: FieldConfig, env: FieldEnv): FieldConfig {
    // Grafana's gauge takes percent for what they are, and not from the smallest to the largest.
    val hundred = when (config.unit.takeIf { env.panelType == "gauge" && field.type == FieldType.NUMBER }) {
        "percent" -> 100.0
        "percentunit" -> 1.0
        else -> null
    }
    return config.copy(
        color = config.color ?: FieldColor(defaultColorMode(env.panelType, config.thresholds != null)),
        thresholds = config.thresholds ?: DEFAULT_THRESHOLDS,
        min = config.min ?: hundred?.let { 0.0 },
        max = config.max ?: hundred,
    ).withOrderedRange()
}

private fun FieldConfig.withOrderedRange() = if (min != null && max != null && min > max) copy(min = max, max = min) else this

/** The range of a field that doesn't share the panel's. */
internal fun rangeOf(field: Field, config: FieldConfig): ValueRange = if (field.type != FieldType.NUMBER) ValueRange(0.0, 100.0) else ValueRange {
    val (min, max) = if (config.min != null && config.max != null) 0.0 to 0.0 else extent(listOf(Frame(fields = listOf(field))))
    ends(config, min, max)
}

/** What is set, and what isn't from the data, but never the wrong way round. */
private fun ends(config: FieldConfig, min: Double, max: Double): Pair<Double, Double> =
    (config.min ?: minOf(min, config.max ?: min)) to (config.max ?: maxOf(max, config.min ?: max))

/** The smallest and the largest number in all [frames], 0 to 0 when there's none. */
private fun extent(frames: List<Frame>): Pair<Double, Double> {
    var min = Double.POSITIVE_INFINITY
    var max = Double.NEGATIVE_INFINITY
    for (frame in frames) for (field in frame.fields) {
        if (field.type != FieldType.NUMBER) continue
        val numbers = field.numbers
        for (v in numbers) if (!v.isInfinite()) {
            if (v < min) min = v
            if (v > max) max = v
        }
        if (field.config.isNullZero && field.values.any { it == null }) {
            min = minOf(min, 0.0)
            max = maxOf(max, 0.0)
        }
    }
    return if (min <= max) min to max else 0.0 to 0.0
}

/** Changes settings one property after another, as overrides do. */
private class Settings(private val configs: MutableMap<Field, FieldConfig>, private val field: Field, private val scope: DataScope) {
    /** The properties of type list that an override has set, for later ones add to it. */
    private val lists = HashSet<String>()

    fun set(id: String, value: Any?) {
        val text = value?.toString()
        val number = numberOf(value).takeIf { !it.isNaN() }
        val config = configs.getValue(field)
        configs[field] = when (id) {
            "displayName" -> config.copy(displayName = text?.let(scope::fill))
            "description" -> config.copy(description = text)
            "unit" -> config.copy(unit = text)
            "decimals" -> config.copy(decimals = number?.toInt())
            "min" -> config.copy(min = number)
            "max" -> config.copy(max = number)
            "fieldMinMax" -> config.copy(fieldMinMax = value as? Boolean)
            "noValue" -> config.copy(noValue = text?.let(scope::fill))
            "nullValueMode" -> config.copy(nullValueMode = text)
            "color" -> config.copy(color = parseColor(value as? JSONObject))
            "thresholds" -> config.copy(thresholds = parseThresholds(value as? JSONObject))
            // The newest come first, for the first that fits a value counts.
            "mappings" -> config.copy(mappings = if (value == null) emptyList() else parseMappings(value as? JSONArray) + config.mappings)
            "links" -> config.copy(links = if (value == null) emptyList() else parseLinks(value as? JSONArray) + config.links)
            else -> if (id.startsWith("custom.")) config.copy(custom = withCustom(config.custom, id.removePrefix("custom."), id, value)) else config
        }
    }

    private fun withCustom(custom: JSONObject, path: String, id: String, value: Any?): JSONObject {
        val key = path.substringBefore('.')
        val copy = copyOf(custom)
        if (key.length < path.length) {
            val inner = copy.opt(key) as? JSONObject
            if (inner != null || value != null) copy.put(key, withCustom(inner ?: JSONObject(), path.substring(key.length + 1), id, value))
            return copy
        }
        val old = copy.opt(key) as? JSONArray
        when {
            value == null -> copy.remove(key)
            // The calculations under a column replace those of the whole table; other lists grow.
            value is JSONArray && old != null && (id != "custom.footer.reducers" || id in lists) -> copy.put(key, JSONArray().also { all ->
                for (list in listOf(value, old)) for (i in 0 until list.length()) all.put(list.get(i))
            })
            else -> copy.put(key, value)
        }
        if (value is JSONArray) lists += id
        return copy
    }
}

internal val FieldConfig.isNullZero: Boolean get() = nullValueMode == "null as zero" || nullValueMode == "nullAsZero"
