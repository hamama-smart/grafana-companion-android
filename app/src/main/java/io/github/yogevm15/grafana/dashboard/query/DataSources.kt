package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.assistant.engine.obj
import io.github.yogevm15.grafana.dashboard.model.DataSourceRef
import io.github.yogevm15.grafana.dashboard.model.text
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import org.json.JSONObject

class DataSourceInfo(
    val uid: String, val name: String, val type: String, val isDefault: Boolean,
    /** Whether the server can query it. */
    val hasBackend: Boolean,
    val settings: JSONObject,
    /** What Grafana 8 calls it in some places. */
    val number: Long? = null,
)

/** The data sources of the server, from `api/frontend/settings`. */
class DataSources(
    val all: List<DataSourceInfo>,
    /** What channels of Grafana Live start with on servers since 12.4; null when it's the organization's id. */
    val liveNamespace: String? = null,
) {
    val default: DataSourceInfo? get() = all.firstOrNull { it.isDefault }

    /** The data source a panel names by UID, name, type or variable; null when there's none. */
    fun resolve(ref: DataSourceRef?, interpolator: Interpolator = Interpolator.None): DataSourceInfo? {
        val uid = ref?.uid?.let { interpolator.replace(it) }?.ifEmpty { null }
        if (uid != null && uid != "default") return byName(uid)
        val type = ref?.type?.let { interpolator.replace(it) }?.ifEmpty { null } ?: return default
        return when (type) {
            // Grafana's own is written with either type.
            "datasource", "grafana" -> byName(GRAFANA)
            "mixed" -> byName(MIXED)
            else -> all.firstOrNull { it.type == type && it.isDefault } ?: all.firstOrNull { it.type == type }
        }
    }

    private fun byName(name: String) = all.firstOrNull { it.uid == name } ?: all.firstOrNull { it.name == name }

    companion object {
        const val MIXED = "-- Mixed --"
        const val DASHBOARD = "-- Dashboard --"
        const val GRAFANA = "-- Grafana --"
        const val EXPRESSION = "__expr__"

        fun parse(settings: JSONObject): DataSources {
            val list = settings.obj("datasources") ?: return DataSources(emptyList())
            val default = settings.text("defaultDatasource")
            return DataSources(
                list.keys().asSequence().mapNotNull { list.obj(it) }.map { d ->
                    DataSourceInfo(
                        // Grafana's own go by their names.
                        uid = d.text("uid") ?: d.text("name").orEmpty(), name = d.text("name").orEmpty(), type = d.text("type").orEmpty(),
                        isDefault = if (default == null) d.optBoolean("isDefault") else d.text("name") == default,
                        // Only there when it's true.
                        hasBackend = d.obj("meta")?.optBoolean("backend") ?: true,
                        settings = d.obj("jsonData") ?: JSONObject(), number = d.optLong("id").takeIf { it > 0 },
                    )
                }.toList(),
                settings.text("namespace")?.takeIf { settings.optBoolean("liveNamespaced") },
            )
        }
    }
}
