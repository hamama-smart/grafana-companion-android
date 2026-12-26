package io.github.yogevm15.grafana.assistant.ui.markdown

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight

private val WORDS = mapOf(
    "sql" to (
        "select from where group by order having limit offset join left right inner outer full cross on as and or not in is null " +
            "between like distinct union all case when then else end with insert update delete create table asc desc interval over partition"
        ).split(' ').toSet(),
    "promql" to (
        "sum avg min max count stddev quantile topk bottomk rate irate increase delta histogram_quantile by without on ignoring " +
            "group_left group_right offset and or unless bool label_replace avg_over_time max_over_time min_over_time sum_over_time " +
            "count_over_time absent time vector clamp_max clamp_min json logfmt unwrap line_format"
        ).split(' ').toSet(),
    "json" to setOf("true", "false", "null"),
)
private val CODE_WORDS =
    ("if else for while return function const let var val fun class import from export def in not and or true false null None True False " +
        "echo export then fi do done case esac").split(' ').toSet()
private val ALIASES = mapOf("postgresql" to "sql", "mysql" to "sql", "logql" to "promql", "traceql" to "promql", "prometheus" to "promql", "jsonc" to "json")

private val TOKEN = Regex(
    "(?<comment>--[^\\n]*|//[^\\n]*|(?<=^|\\s)#[^\\n]*|/\\*[\\s\\S]*?\\*/)" +
        "|(?<string>\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'|`[^`\\n]*`)" +
        "|(?<number>\\b\\d+(?:\\.\\d+)?[a-zA-Z]{0,2}\\b)" +
        "|(?<macro>\\\$__?\\w+)" +
        "|(?<word>[A-Za-z_][A-Za-z0-9_]*)",
    RegexOption.MULTILINE,
)
private const val MAX_HIGHLIGHTED = 20_000

/** Colors keywords, strings, numbers and comments; enough to read a query by. */
fun highlight(code: String, language: String, colors: ColorScheme): AnnotatedString {
    if (code.length > MAX_HIGHLIGHTED || language in setOf("", "text", "txt", "plaintext")) return AnnotatedString(code)
    val lang = ALIASES[language] ?: language
    val words = WORDS[lang] ?: CODE_WORDS
    val keyword = SpanStyle(color = colors.primary, fontWeight = FontWeight.Medium)
    val string = SpanStyle(color = colors.tertiary)
    val number = SpanStyle(color = colors.secondary)
    val comment = SpanStyle(color = colors.onSurfaceVariant)
    return buildAnnotatedString {
        append(code)
        for (m in TOKEN.findAll(code)) {
            val style = when {
                m.groups[1] != null -> comment
                m.groups[2] != null -> string
                m.groups[3] != null -> number
                m.groups[4] != null -> keyword
                (if (lang == "sql") m.value.lowercase() else m.value) in words -> keyword
                else -> null
            }
            if (style != null) addStyle(style, m.range.first, m.range.last + 1)
        }
    }
}
