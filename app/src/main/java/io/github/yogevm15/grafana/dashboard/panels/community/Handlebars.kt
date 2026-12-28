package io.github.yogevm15.grafana.dashboard.panels.community

import io.github.yogevm15.grafana.dashboard.field.jsText
import io.github.yogevm15.grafana.dashboard.field.parseNumber
import io.github.yogevm15.grafana.dashboard.field.toFixed

// Templates in the language of handlebarsjs.com, as Business Text panels are written in. Values are null, Boolean, Number, String,
// List and Map, and compare, count as true and turn into text as in JavaScript.

internal class TemplateException(message: String) : Exception(message)

/** Already HTML, so it isn't escaped again. */
internal class SafeHtml(val html: String)

/** What a helper is called with. */
internal class HelperCall(val arguments: List<Any?>, val named: Map<String, Any?>, val context: Any?, val root: Any?) {
    operator fun get(i: Int): Any? = arguments.getOrNull(i)
    fun text(i: Int): String = templateText(get(i))
}

internal typealias Helper = (HelperCall) -> Any?

internal class Template private constructor(private val nodes: List<Node>) {
    /** The names of all that is called with arguments, but isn't in [known] or part of the language. */
    fun unknownHelpers(known: Set<String>): Set<String> = mutableSetOf<String>().also { found ->
        fun look(e: Expression) {
            if (e is Call) {
                val name = e.name
                if (name != null && (e.arguments.isNotEmpty() || e.named.isNotEmpty()) && name !in known && name !in BUILT_IN) found += name
                e.arguments.forEach(::look)
                e.named.values.forEach(::look)
            }
        }
        fun look(all: List<Node>) {
            for (node in all) when (node) {
                is Output -> look(node.call)
                is Block -> { look(node.call); look(node.body); look(node.otherwise) }
                is Partial -> look(node.fallback)
                is Words -> Unit
            }
        }
        look(nodes)
    }

    /** @throws TemplateException when a helper or partial isn't there, or it doesn't come to an end */
    fun render(data: Any?, helpers: Map<String, Helper>, partials: Map<String, Template> = emptyMap()): String =
        Rendering(helpers, partials, data).apply { write(nodes, Scope(data, null, mapOf("root" to data))) }.out.toString()

    companion object {
        /** @throws TemplateException when it isn't well-formed */
        fun parse(source: String): Template = Template(TemplateParser(source).parse())
    }
}

private val BUILT_IN = setOf("if", "unless", "each", "with", "lookup", "log")

private sealed interface Node
private class Words(val text: String) : Node
private class Output(val call: Expression, val isRaw: Boolean) : Node
private class Block(val call: Call, val names: List<String>, val body: List<Node>, val otherwise: List<Node>, val isInverse: Boolean) : Node
private class Partial(val name: String, val context: Expression?, val named: Map<String, Expression>, val fallback: List<Node>, val definition: Boolean = false) : Node

private sealed interface Expression
private class Literal(val value: Any?) : Expression
private class Path(val up: Int, /** `@index` and the like. */ val isData: Boolean, val parts: List<String>, val isPlain: Boolean) : Expression
private class Call(val target: Expression, val arguments: List<Expression>, val named: Map<String, Expression>) : Expression {
    /** What the helper is called, when it can be one. */
    val name: String? get() = (target as? Path)?.takeIf { it.isPlain }?.parts?.singleOrNull()
}

private class Scope(val context: Any?, val parent: Scope?, val data: Map<String, Any?>, val names: Map<String, Any?> = emptyMap())

private class TemplateParser(private val source: String) {
    private class Tag(val kind: Char, val inside: String, val isRaw: Boolean, val start: Int, val end: Int)

    private class Open(val tag: Tag?, val call: Call?, val names: List<String>, val isInverse: Boolean, /** `{{else if}}` ends together with what it belongs to. */ val isChained: Boolean = false) {
        val body = mutableListOf<Node>()
        val otherwise = mutableListOf<Node>()
        var isElse = false
        fun add(node: Node) { (if (isElse) otherwise else body) += node }
    }

    private val open = ArrayDeque<Open>().apply { add(Open(null, null, emptyList(), false)) }

    fun parse(): List<Node> {
        var at = 0
        var trims = false
        while (true) {
            val tag = next(at)
            var words = source.substring(at, tag?.start ?: source.length)
            if (trims) words = words.trimStart()
            // A tag that isn't followed by a value and has a line for itself takes that line away.
            val stands = tag != null && tag.kind in ALONE && standsAlone(tag)
            if (tag != null && source.startsWith("~", tag.start + braces(tag))) words = words.trimEnd()
            else if (stands) words = words.substring(0, words.lastIndexOf('\n') + 1)
            if (words.isNotEmpty()) open.last().add(Words(words.replace("\\{{", "{{")))
            if (tag == null) break
            read(tag)
            trims = source[tag.end - braces(tag) - 1] == '~'
            at = tag.end
            if (stands && !trims) at = source.indexOf('\n', at).let { if (it < 0) source.length else it + 1 }
        }
        while (open.last().isChained) close()
        if (open.size > 1) throw TemplateException("{{#${open.last().call?.name ?: open.last().tag?.inside?.trim()}}} isn't closed")
        return open.first().body
    }

    private fun braces(tag: Tag) = if (tag.isRaw && source.startsWith("{{{", tag.start)) 3 else 2

    private fun next(from: Int): Tag? {
        var start = source.indexOf("{{", from)
        while (start > 0 && source[start - 1] == '\\') start = source.indexOf("{{", start + 2)
        if (start < 0) return null
        val isTriple = source.startsWith("{{{", start)
        var at = start + if (isTriple) 3 else 2
        if (source.startsWith("~", at)) at++
        while (at < source.length && source[at].isWhitespace()) at++
        val kind = source.getOrElse(at) { ' ' }
        if (kind == '!') {
            val isLong = source.startsWith("!--", at)
            val end = source.indexOf(if (isLong) "--" else "}}", at + 3).let { if (it >= 0 && isLong) source.indexOf("}}", it) else it }
            if (end < 0) throw TemplateException("A comment isn't closed")
            return Tag('!', "", false, start, end + 2)
        }
        val closing = if (isTriple) "}}}" else "}}"
        val end = endOf(at, closing)
        val inside = source.substring(at, end).trimEnd().removeSuffix("~")
        val isSpecial = !isTriple && kind in "#/^>&"
        val isElse = !isTriple && ELSE.containsMatchIn(inside)
        return Tag(
            if (isElse) 'e' else if (isSpecial && kind != '&') kind else ' ', if (isSpecial) inside.drop(1) else inside, isTriple || kind == '&', start, end + closing.length,
        )
    }

    /** Braces inside of quotes don't count. */
    private fun endOf(from: Int, closing: String): Int {
        var quote = ' '
        for (i in from until source.length) {
            val c = source[i]
            if (quote != ' ') { if (c == quote) quote = ' ' }
            else if (c == '"' || c == '\'') quote = c
            else if (source.startsWith(closing, i)) return i
        }
        throw TemplateException("“${source.substring(from).take(20)}” isn't closed")
    }

    private fun standsAlone(tag: Tag): Boolean {
        var i = tag.start - 1
        while (i >= 0 && source[i] != '\n') if (!source[i--].isWhitespace()) return false
        i = tag.end
        while (i < source.length && source[i] != '\n') if (!source[i++].isWhitespace()) return false
        return true
    }

    private fun read(tag: Tag) {
        when (tag.kind) {
            '!' -> Unit
            '#' -> {
                val isPartial = tag.inside.startsWith(">")
                val isInline = tag.inside.startsWith("*")
                val (call, names) = ExpressionParser(tag.inside.trimStart('>', '*')).block()
                open += Open(Tag(if (isPartial) '>' else if (isInline) '*' else '#', tag.inside, false, tag.start, tag.end), call, names, false)
            }
            '^' -> if (tag.inside.isBlank()) otherwise() else ExpressionParser(tag.inside).block().let { (call, names) -> open += Open(tag, call, names, true) }
            'e' -> {
                otherwise()
                val rest = tag.inside.trim().removePrefix("else").trim()
                if (rest.isNotEmpty()) ExpressionParser(rest).block().let { (call, names) -> open += Open(tag, call, names, false, isChained = true) }
            }
            '/' -> {
                while (open.last().isChained) close()
                val name = tag.inside.trim()
                val expected = open.last().tag?.inside?.trim()?.trimStart('>', '*', ' ')?.split(SPACE)?.first() ?: throw TemplateException("{{/$name}} closes nothing")
                if (open.last().tag?.kind != '*' && name != expected) throw TemplateException("{{#$expected}} is closed by {{/$name}}")
                close()
            }
            '>' -> ExpressionParser(tag.inside).call().let { open.last().add(partial(it, emptyList())) }
            else -> open.last().add(Output(ExpressionParser(tag.inside).call().let { if (it.arguments.isEmpty() && it.named.isEmpty() && it.target is Literal) it.target else it }, tag.isRaw))
        }
    }

    private fun otherwise() {
        if (open.size < 2) throw TemplateException("{{else}} belongs to nothing")
        // A further {{else}} belongs to the last {{else if}}.
        open.last().isElse = true
    }

    private fun partial(call: Call, fallback: List<Node>) =
        Partial((call.target as? Path)?.parts?.joinToString("/") ?: ((call.target as? Literal)?.value ?: "").toString(), call.arguments.firstOrNull(), call.named, fallback)

    private fun close() {
        val done = open.removeLast()
        val call = done.call!!
        open.last().add(
            when (done.tag?.kind) {
                '>' -> partial(call, done.body)
                '*' -> Partial((call.arguments.firstOrNull() as? Literal)?.value.toString(), null, emptyMap(), done.body, definition = true)
                else -> Block(call, done.names, done.body, done.otherwise, done.isInverse)
            },
        )
    }

    private companion object {
        const val ALONE = "#/^e!>"
        val ELSE = Regex("^else(\\s|$)")
        val SPACE = Regex("\\s+")
    }
}

/** Reads what stands between the braces: `helper path "text" (inner call) name=value as |a b|`. */
private class ExpressionParser(private val text: String) {
    private var at = 0
    private var depth = 0

    private fun skip() { while (at < text.length && text[at].isWhitespace()) at++ }
    private fun fail(): Nothing = throw TemplateException("Can't read “${text.trim()}”")

    fun call(): Call = inner().also { skip(); if (at < text.length) fail() }

    fun block(): Pair<Call, List<String>> {
        val call = inner()
        val names = AS.find(text, at)
        if (names == null && text.substring(at).isNotBlank()) fail()
        return call to names?.groupValues?.get(1)?.trim()?.split(SPACE).orEmpty()
    }

    private fun inner(): Call {
        val target = one()
        val arguments = mutableListOf<Expression>()
        val named = linkedMapOf<String, Expression>()
        while (true) {
            skip()
            if (at >= text.length || text[at] == ')' || AS.matchesAt(text, at)) break
            val name = NAME.matchAt(text, at)
            if (name == null) arguments += one() else {
                at += name.value.length
                named[name.groupValues[1]] = one()
            }
        }
        return Call(target, arguments, named)
    }

    private fun one(): Expression {
        skip()
        val c = text.getOrNull(at) ?: fail()
        if (c == '(') {
            at++
            if (++depth > MAX_DEPTH) fail()
            val call = inner()
            depth--
            if (text.getOrNull(at) != ')') fail()
            at++
            return call
        }
        if (c == '"' || c == '\'') {
            val end = text.indexOf(c, at + 1)
            if (end < 0) fail()
            return Literal(text.substring(at + 1, end)).also { at = end + 1 }
        }
        val word = PATH.matchAt(text, at)?.value?.takeIf { it.isNotEmpty() } ?: fail()
        at += word.length
        return when (word) {
            "true" -> Literal(true)
            "false" -> Literal(false)
            "null", "undefined" -> Literal(null)
            else -> if (NUMBER.matches(word)) Literal(word.toDouble()) else path(word)
        }
    }

    private fun path(word: String): Path {
        var rest = word
        val isData = rest.startsWith("@")
        if (isData) rest = rest.drop(1)
        var up = 0
        while (rest.startsWith("../") || rest == "..") { up++; rest = rest.removePrefix("..").removePrefix("/") }
        val parts = PART.findAll(rest).map { m -> if (m.value.startsWith("[")) m.value.drop(1).dropLast(1) else m.value }.toList()
        val isPlain = !isData && up == 0 && !rest.startsWith(".") && parts.firstOrNull() != "this"
        return Path(up, isData, parts.let { if (it.firstOrNull() == "this") it.drop(1) else it }, isPlain)
    }

    private companion object {
        /** Calls inside of calls. */
        const val MAX_DEPTH = 100
        val SPACE = Regex("\\s+")
        val AS = Regex("\\s*as\\s+\\|([^|]*)\\|\\s*$")
        val NAME = Regex("([^\\s=()\"'|\\[\\]{}]+|\\[[^]]*])\\s*=\\s*")
        val PATH = Regex("(?:\\[[^]]*]|[^\\s()\"'=|\\[\\]{}]++)*+")
        val PART = Regex("\\[[^]]*]|[^./\\[\\]]+")
        val NUMBER = Regex("-?[0-9]+(\\.[0-9]+)?")
    }
}

private class Rendering(private val helpers: Map<String, Helper>, private val partials: Map<String, Template>, private val root: Any?) {
    val out = StringBuilder()
    private val inline = HashMap<String, List<Node>>()
    private var depth = 0

    fun write(nodes: List<Node>, scope: Scope) {
        if (out.length > MAX_LENGTH || depth > MAX_DEPTH) throw TemplateException("The template never ends")
        depth++
        for (node in nodes) when (node) {
            is Words -> out.append(node.text)
            is Output -> value(node.call, scope).let { v -> if (v is SafeHtml) out.append(v.html) else out.append(templateText(v).let { if (node.isRaw) it else escaped(it) }) }
            is Block -> write(node, scope)
            is Partial -> write(node, scope)
        }
        depth--
    }

    private fun write(partial: Partial, scope: Scope) {
        if (partial.definition) {
            inline[partial.name] = partial.fallback
            return
        }
        val base = if (partial.context == null) scope.context else value(partial.context, scope)
        val context = if (partial.named.isEmpty()) base else (base as? Map<*, *>).orEmpty() + partial.named.mapValues { value(it.value, scope) }
        val inner = Scope(context, scope, scope.data)
        val own = inline[partial.name]
        val template = partials[partial.name]
        when {
            own != null -> write(own, inner)
            template != null -> out.append(template.render(context, helpers, partials - partial.name))
            partial.fallback.isNotEmpty() -> write(partial.fallback, inner)
            else -> throw TemplateException("The partial “${partial.name}” isn't there")
        }
    }

    private fun write(block: Block, scope: Scope) {
        val body = if (block.isInverse) block.otherwise else block.body
        val otherwise = if (block.isInverse) block.body else block.otherwise
        val call = block.call
        fun argument() = call.arguments.firstOrNull()?.let { value(it, scope) }
        val isHelper = call.arguments.isNotEmpty() || call.named.isNotEmpty() || helpers.containsKey(call.name)
        when {
            call.name == "if" || call.name == "unless" -> {
                val v = argument()
                val isTrue = v is Number && v.toDouble() == 0.0 && call.named["includeZero"]?.let { value(it, scope) } == true || !isBlank(v)
                write(if (isTrue == (call.name == "if")) body else otherwise, scope)
            }
            call.name == "each" -> each(argument(), block.names, body, otherwise, scope)
            call.name == "with" -> argument().let { v ->
                if (isBlank(v)) write(otherwise, scope) else write(body, Scope(v, scope, scope.data, block.names.firstOrNull()?.let { mapOf(it to v) }.orEmpty()))
            }
            // Any other helper decides by its result, as does a plain value: a list goes through all, an object goes into it.
            else -> when (val v = value(call, scope)) {
                is List<*> -> each(v, block.names, body, otherwise, scope)
                is Map<*, *> -> if (isHelper) write(body, scope) else write(body, Scope(v, scope, scope.data))
                null, false, "" -> write(otherwise, scope)
                else -> write(body, if (v == true || isHelper) scope else Scope(v, scope, scope.data))
            }
        }
    }

    private fun each(of: Any?, names: List<String>, body: List<Node>, otherwise: List<Node>, scope: Scope) {
        val entries: List<Pair<Any, Any?>> = when (of) {
            is List<*> -> of.mapIndexed { i, v -> i.toLong() to v }
            is Map<*, *> -> of.map { (k, v) -> k.toString() to v }
            else -> emptyList()
        }
        if (entries.isEmpty()) return write(otherwise, scope)
        entries.forEachIndexed { i, (key, v) ->
            val data = scope.data + mapOf("index" to i.toLong(), "key" to key, "first" to (i == 0), "last" to (i == entries.lastIndex))
            write(body, Scope(v, scope, data, names.zip(listOf(v, key)).toMap()))
        }
    }

    private fun value(e: Expression, scope: Scope): Any? = when (e) {
        is Literal -> e.value
        is Path -> find(e, scope)
        is Call -> {
            val name = e.name
            val helper = helpers[name]
            fun call(helper: Helper) = helper(HelperCall(e.arguments.map { value(it, scope) }, e.named.mapValues { value(it.value, scope) }, scope.context, root))
            when {
                name == "lookup" -> member(value(e.arguments.getOrNull(0) ?: Literal(null), scope), value(e.arguments.getOrNull(1) ?: Literal(null), scope))
                name == "log" -> null
                helper != null -> call(helper)
                e.arguments.isEmpty() && e.named.isEmpty() -> value(e.target, scope)
                else -> throw TemplateException("There's no helper “${name ?: "?"}”")
            }
        }
    }

    private fun find(path: Path, scope: Scope): Any? {
        var at = scope
        repeat(path.up) { at = at.parent ?: return null }
        val first = path.parts.firstOrNull()
        if (path.isData) return path.parts.drop(1).fold(at.data[first]) { v, part -> member(v, part) }
        if (path.isPlain && first != null) {
            var named: Scope? = at
            while (named != null) {
                if (named.names.containsKey(first)) return path.parts.drop(1).fold(named.names[first]) { v, part -> member(v, part) }
                named = named.parent
            }
        }
        return path.parts.fold(at.context) { v, part -> member(v, part) }
    }

    private companion object {
        const val MAX_LENGTH = 400_000
        const val MAX_DEPTH = 60
    }
}

private fun member(of: Any?, key: Any?): Any? = when (of) {
    is Map<*, *> -> templateText(key).let { of[it] }
    is List<*> -> if (key == "length") of.size.toLong() else templateText(key).toIntOrNull()?.let(of::getOrNull)
    is String -> if (key == "length") of.length.toLong() else templateText(key).toIntOrNull()?.let { of.getOrNull(it)?.toString() }
    else -> null
}

/** What `{{#if}}` takes for nothing. */
private fun isBlank(value: Any?): Boolean = !isTrue(value) || value is List<*> && value.isEmpty()

/** Whether JavaScript takes it for true. */
internal fun isTrue(value: Any?): Boolean = when (value) {
    null, false, "" -> false
    is Number -> value.toDouble().let { it != 0.0 && !it.isNaN() }
    else -> true
}

internal fun templateText(value: Any?): String = when (value) {
    null -> ""
    is Double -> jsText(value)
    is List<*> -> value.joinToString(",") { templateText(it) }
    is Map<*, *> -> "[object Object]"
    is SafeHtml -> value.html
    else -> value.toString()
}

private fun escaped(text: String): String = buildString(text.length + 8) {
    for (c in text) when (c) {
        '&' -> append("&amp;")
        '<' -> append("&lt;")
        '>' -> append("&gt;")
        '"' -> append("&quot;")
        '\'' -> append("&#x27;")
        '`' -> append("&#x60;")
        '=' -> append("&#x3D;")
        else -> append(c)
    }
}

/** `===` */
private fun isSame(a: Any?, b: Any?): Boolean = if (a is Number && b is Number) a.toDouble() == b.toDouble() else a == b

private fun compare(a: Any?, b: Any?, test: (Int) -> Boolean): Boolean {
    if (a is String && b is String) return test(a.compareTo(b))
    fun number(v: Any?): Double = when (v) {
        null -> 0.0
        is Number -> v.toDouble()
        is Boolean -> if (v) 1.0 else 0.0
        is String -> if (v.isBlank()) 0.0 else parseNumber(v)
        else -> Double.NaN
    }
    val x = number(a)
    val y = number(b)
    return !x.isNaN() && !y.isNaN() && test(x.compareTo(y))
}

/** The helpers of the Business Text plugin that don't need to know where the panel is. */
internal val TEXT_HELPERS: Map<String, Helper> = mapOf(
    "and" to { c -> if (isTrue(c[0])) c[1] else c[0] },
    "or" to { c -> if (isTrue(c[0])) c[0] else c[1] },
    "not" to { c -> !isTrue(c[0]) },
    "eq" to { c -> isSame(c[0], c[1]) },
    "unlessEq" to { c -> !isSame(c[0], c[1]) },
    "gt" to { c -> compare(c[0], c[1]) { it > 0 } },
    "gte" to { c -> compare(c[0], c[1]) { it >= 0 } },
    "lt" to { c -> compare(c[0], c[1]) { it < 0 } },
    "lte" to { c -> compare(c[0], c[1]) { it <= 0 } },
    "contains" to { c -> c[0].let { v -> if (v is List<*>) v.any { isSame(it, c[1]) } else v != null && c.text(1) in templateText(v) } },
    "startsWith" to { c -> c.text(0).startsWith(c.text(1)) },
    "endsWith" to { c -> c.text(0).endsWith(c.text(1)) },
    "match" to { c -> runCatching { Regex(c.text(1)).containsMatchIn(c.text(0)) }.getOrDefault(false) },
    "split" to { c -> c.text(0).split(c.text(1)).let { if (c.text(1).isEmpty()) it.filter(String::isNotEmpty) else it } },
    "join" to { c -> (c[0] as? List<*>)?.joinToString(if (c.arguments.size > 1) c.text(1) else ",") { templateText(it) }.orEmpty() },
    "toFixed" to { c -> (c[0] as? Number)?.let { n -> (c[1] as? Number)?.let { toFixed(n.toDouble(), it.toInt().coerceIn(0, 100)) } } ?: "0" },
    "json" to { c -> prettyJson(c[0]) },
)

/** `JSON.stringify(value, null, 2)` */
internal fun prettyJson(value: Any?): String = buildString { pretty(value, "", this) }

private fun pretty(value: Any?, indent: String, out: StringBuilder) {
    when (value) {
        is Map<*, *> -> list(value.entries, '{', '}', indent, out) { (k, v), inner -> out.append(quoted(k.toString())).append(": "); pretty(v, inner, out) }
        is List<*> -> list(value, '[', ']', indent, out) { v, inner -> pretty(v, inner, out) }
        is Double -> out.append(if (value.isFinite()) jsText(value) else "null")
        is String -> out.append(quoted(value))
        else -> out.append(value.toString())
    }
}

private fun <T> list(all: Collection<T>, open: Char, close: Char, indent: String, out: StringBuilder, write: (T, String) -> Unit) {
    out.append(open)
    val inner = "$indent  "
    all.forEachIndexed { i, v -> out.append(if (i > 0) ",\n" else "\n").append(inner); write(v, inner) }
    if (all.isNotEmpty()) out.append('\n').append(indent)
    out.append(close)
}

private fun quoted(text: String): String = buildString {
    append('"')
    for (c in text) when {
        c == '"' -> append("\\\"")
        c == '\\' -> append("\\\\")
        c == '\n' -> append("\\n")
        c == '\r' -> append("\\r")
        c == '\t' -> append("\\t")
        c < ' ' -> append("\\u%04x".format(c.code))
        else -> append(c)
    }
    append('"')
}
