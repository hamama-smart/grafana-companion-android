package io.github.yogevm15.grafana.dashboard.model

import org.json.JSONObject

/** A variable as saved. What it stands for now is kept elsewhere. */
sealed interface Variable {
    val name: String
    val label: String?
    val description: String?
    val hide: Hide
    /** What was saved with the dashboard. */
    val current: Choice

    enum class Hide { NO, LABEL, YES }

    /** Values that can be picked from a list. */
    sealed interface Listed : Variable {
        val isMulti: Boolean
        val includeAll: Boolean
        /** What "All" stands for, when it isn't all values. */
        val allValue: String?
        /** Whether other values may be typed in. */
        val allowCustom: Boolean
        val options: List<Option>
    }

    data class Query(
        override val name: String, override val label: String?, override val description: String?, override val hide: Hide, override val current: Choice,
        override val isMulti: Boolean, override val includeAll: Boolean, override val allValue: String?, override val allowCustom: Boolean,
        override val options: List<Option>,
        val dataSource: DataSourceRef?,
        /** An object, or a text in older dashboards, kept as {"query": text}. */
        val query: JSONObject,
        val regex: String?,
        /** "text" to apply [regex] to the name instead of the value. */
        val regexApplyTo: String? = null,
        val sort: Sort = Sort.NONE,
        val refresh: Refresh = Refresh.ON_LOAD,
        /** Options that never come from the query. */
        val staticOptions: List<Option> = emptyList(),
        val staticOptionsFirst: Boolean = true,
    ) : Listed

    data class Custom(
        override val name: String, override val label: String?, override val description: String?, override val hide: Hide, override val current: Choice,
        override val isMulti: Boolean, override val includeAll: Boolean, override val allValue: String?, override val allowCustom: Boolean,
        override val options: List<Option>,
        /** "a, b, name : value", or JSON. */
        val query: String,
        val isJson: Boolean = false,
    ) : Listed

    data class DataSource(
        override val name: String, override val label: String?, override val description: String?, override val hide: Hide, override val current: Choice,
        override val isMulti: Boolean, override val includeAll: Boolean, override val allValue: String?, override val allowCustom: Boolean,
        override val options: List<Option>,
        val pluginId: String,
        val regex: String?,
    ) : Listed

    data class Interval(
        override val name: String, override val label: String?, override val description: String?, override val hide: Hide, override val current: Choice,
        /** "1m,10m,1h" */
        val query: String,
        val auto: Boolean, val autoCount: Int, val autoMin: String,
    ) : Variable

    data class Text(
        override val name: String, override val label: String?, override val description: String?, override val hide: Hide, override val current: Choice,
    ) : Variable

    data class Constant(override val name: String, override val label: String?, override val description: String?, override val hide: Hide, override val current: Choice) : Variable

    data class Switch(
        override val name: String, override val label: String?, override val description: String?, override val hide: Hide, override val current: Choice,
        val enabledValue: String, val disabledValue: String,
    ) : Variable

    /** Filters that are added to every query of one data source. */
    data class AdHoc(
        override val name: String, override val label: String?, override val description: String?, override val hide: Hide, override val current: Choice,
        val dataSource: DataSourceRef?, val filters: List<AdHocFilter>, val baseFilters: List<AdHocFilter>,
    ) : Variable

    data class GroupBy(
        override val name: String, override val label: String?, override val description: String?, override val hide: Hide, override val current: Choice,
        val dataSource: DataSourceRef?, val options: List<Option>,
    ) : Variable

    enum class Refresh { NEVER, ON_LOAD, ON_TIME_CHANGE }
    enum class Sort { NONE, ALPHA_ASC, ALPHA_DESC, NUM_ASC, NUM_DESC, ALPHA_IGNORE_CASE_ASC, ALPHA_IGNORE_CASE_DESC, NATURAL_ASC, NATURAL_DESC }
}

data class Option(
    val text: String,
    val value: String,
    /** What else is known of it, for `${name.key}`: texts, numbers, maps and lists. */
    val properties: Map<String, Any?> = emptyMap(),
)

data class AdHocFilter(val key: String, val operator: String, val value: String, val values: List<String> = listOf(value))

/** What is picked: one value, several, or all. */
data class Choice(val options: List<Option> = emptyList(), val isAll: Boolean = false) {
    val values: List<String> get() = options.map { it.value }

    companion object {
        /** How Grafana writes "All" in links and dashboards. */
        const val ALL = "\$__all"
        fun of(value: String, text: String = value) = if (value == ALL) Choice(listOf(Option("All", ALL)), true) else Choice(listOf(Option(text, value)))
    }
}
