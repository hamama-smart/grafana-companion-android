package io.github.yogevm15.grafana.dashboard.query

import io.github.yogevm15.grafana.dashboard.frame.Field
import io.github.yogevm15.grafana.dashboard.frame.FieldType
import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.frame.FrameMeta
import io.github.yogevm15.grafana.dashboard.frame.LiveBuffer
import io.github.yogevm15.grafana.dashboard.frame.frameOfColumns
import io.github.yogevm15.grafana.dashboard.model.asDouble
import io.github.yogevm15.grafana.dashboard.model.text
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.json.JSONObject

// The streams that Grafana's page makes up itself for its test data source.

/** Makes up rows for some moments. */
internal fun interface Maker {
    fun rows(times: List<Long>): Frame
}

/** A random walk with bands around it. */
internal class Signal(private val alias: String?, stream: JSONObject) : Maker {
    private val spread = stream.opt("spread").asDouble() ?: 3.5
    private val noise = stream.opt("noise").asDouble() ?: 2.2
    private val bands = (stream.opt("bands").asDouble()?.toInt() ?: 1).coerceIn(0, 50)
    private var value = Random.nextDouble() * 100

    override fun rows(times: List<Long>): Frame {
        val columns = List(1 + bands * 2) { ArrayList<Any?>(times.size) }
        repeat(times.size) {
            value += (Random.nextDouble() - 0.5) * spread
            var min = value
            var max = value
            columns[0] += value
            for (band in 0 until bands) {
                min -= Random.nextDouble() * noise
                max += Random.nextDouble() * noise
                columns[1 + band * 2] += min
                columns[2 + band * 2] += max
            }
        }
        val names = listOf(alias ?: "value") + (1..bands).flatMap { band -> (if (bands > 1) " $band" else "").let { listOf("Min$it", "Max$it") } }
        val fields = names.zip(columns) { name, values -> Field(name, FieldType.NUMBER, values) }
        return Frame(fields = listOf(Field("time", FieldType.TIME, times)) + fields)
    }
}

internal class LogLines(private val name: String) : Maker {
    override fun rows(times: List<Long>) = Frame(
        name = name,
        fields = listOf(
            Field("line", FieldType.STRING, times.map { List(8) { WORDS.random() }.joinToString(" ") }),
            Field("time", FieldType.TIME, times),
        ),
        meta = FrameMeta(preferredVisualization = "logs"),
    )

    private companion object {
        val WORDS = listOf("lorem", "ipsum", "dolor", "sit", "amet", "consectetur", "adipiscing", "elit", "sed", "do", "eiusmod", "tempor")
    }
}

/** Adds a row every so often, and first those for the time before. */
internal fun madeUp(buffer: LiveBuffer, maker: Maker, stream: JSONObject, local: LocalEnv): Flow<QueryProblem?> = flow {
    val every = (stream.opt("speed").asDouble()?.toLong() ?: 250L).coerceAtLeast(10)
    val most = local.points.coerceIn(2, 1000)
    var next = local.clock() - most * every
    while (true) {
        val now = local.clock()
        next = maxOf(next, now - most * every)
        val times = ArrayList<Long>()
        while (next <= now) {
            times += next
            next += every
        }
        if (times.isNotEmpty()) {
            buffer.push(maker.rows(times))
            emit(null)
        }
        delay(maxOf(next - now, 100))
    }
}

/** A table from comma-separated text with names in the first line. */
internal fun parseCsv(text: String, name: String?, refId: String?): Frame {
    val rows = ArrayList<List<String>>()
    var row = ArrayList<String>()
    val cell = StringBuilder()
    var isQuoted = false
    var i = 0
    fun endCell() {
        row += cell.toString()
        cell.clear()
    }
    while (i < text.length) {
        val c = text[i++]
        when {
            isQuoted -> if (c != '"') cell.append(c) else if (text.getOrNull(i) == '"') cell.append('"').also { i++ } else isQuoted = false
            c == '"' -> isQuoted = true
            c == ',' -> endCell()
            c == '\n' || c == '\r' -> if (row.isNotEmpty() || cell.isNotEmpty()) {
                endCell()
                rows += row
                row = ArrayList()
            }
            else -> cell.append(c)
        }
    }
    if (row.isNotEmpty() || cell.isNotEmpty()) rows += row.also { endCell() }
    val lines = rows.filterNot { it[0].startsWith("#") }
    val names = lines.firstOrNull() ?: return Frame(name, refId)
    return frameOfColumns(names.mapIndexed { column, title -> title to lines.drop(1).map { it.getOrNull(column)?.ifEmpty { null } } }, name, refId)
}
