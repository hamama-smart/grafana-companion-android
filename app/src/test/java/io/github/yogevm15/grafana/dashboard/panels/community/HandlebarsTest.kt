package io.github.yogevm15.grafana.dashboard.panels.community

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class HandlebarsTest {
    private val data = mapOf(
        "name" to "a<b", "count" to 3.0, "zero" to 0.0, "on" to true, "off" to false, "empty" to "", "with space" to "yes",
        "list" to listOf("x", "y"), "none" to emptyList<Any>(), "user" to mapOf("first" to "Ada", "langs" to listOf("ml", "c")),
        "rows" to listOf(mapOf("id" to 1.0, "tags" to listOf("p", "q")), mapOf("id" to 2.0, "tags" to emptyList<String>())),
    )

    private fun fill(template: String, of: Any? = data, partials: Map<String, String> = emptyMap()) =
        Template.parse(template).render(of, TEXT_HELPERS, partials.mapValues { Template.parse(it.value) })

    @Test fun valuesAreEscapedUnlessAskedOtherwise() {
        assertEquals("a&lt;b a<b a<b", fill("{{name}} {{{name}}} {{&name}}"))
        assertEquals("3 true false  x,y", fill("{{count}} {{on}} {{off}} {{missing}} {{list}}"))
        assertEquals("{{name}}", fill("\\{{name}}"))
        assertEquals("ab", fill("a{{! gone }}{{!-- {{also}} --}}b"))
    }

    @Test fun pathsLeadAnywhere() {
        assertEquals("Ada c y yes 2", fill("{{user.first}} {{user.langs.[1]}} {{list.1}} {{[with space]}} {{list.length}}"))
        assertEquals("Ada Ada", fill("{{this.user.first}} {{@root.user.first}}"))
        assertEquals("1", fill("{{data.[0].[0].Value}}", mapOf("data" to listOf(listOf(mapOf("Value" to 1.0))))))
        assertEquals("", fill("{{user.nobody.home}}"))
    }

    @Test fun conditions() {
        assertEquals("yes", fill("{{#if on}}yes{{else}}no{{/if}}"))
        assertEquals("no no no no", listOf("off", "zero", "empty", "none").joinToString(" ") { fill("{{#if $it}}yes{{else}}no{{/if}}") })
        assertEquals("yes", fill("{{#if zero includeZero=true}}yes{{/if}}"))
        assertEquals("no", fill("{{#unless on}}yes{{else}}no{{/unless}}"))
        assertEquals("b", fill("{{#if off}}a{{else if on}}b{{else}}c{{/if}}"))
        assertEquals("c", fill("{{#if off}}a{{else if zero}}b{{else}}c{{/if}}"))
        assertEquals("none", fill("{{^list}}{{/list}}{{^none}}none{{/none}}"))
    }

    @Test fun loops() {
        assertEquals("0:x 1:y! ", fill("{{#each list}}{{@index}}:{{this}}{{#if @last}}!{{/if}} {{/each}}"))
        assertEquals("nothing", fill("{{#each none}}a{{else}}nothing{{/each}}"))
        assertEquals("first=Ada langs=ml,c ", fill("{{#each user}}{{@key}}={{this}} {{/each}}"))
        assertEquals("1pq 2 ", fill("{{#each rows}}{{id}}{{#each tags}}{{this}}{{/each}} {{/each}}"))
        assertEquals("1p1q ", fill("{{#each rows}}{{#each tags}}{{../id}}{{this}}{{/each}}{{#if @first}} {{/if}}{{/each}}"))
        assertEquals("x0y1", fill("{{#each list as |v i|}}{{v}}{{i}}{{/each}}"))
        assertEquals("Ada3", fill("{{#with user}}{{first}}{{../count}}{{/with}}"))
        assertEquals("xy", fill("{{#list}}{{.}}{{/list}}"))
        assertEquals("AdaAda", fill("{{#user}}{{first}}{{/user}}{{#with user as |u|}}{{u.first}}{{/with}}"))
    }

    @Test fun helpers() {
        fun test(expression: String) = fill("{{#if $expression}}1{{else}}0{{/if}}")
        assertEquals("1", test("(eq count 3)"))
        assertEquals("0", test("(eq count \"3\")"))
        assertEquals("1", test("(unlessEq user.first 'Bob')"))
        assertEquals("1", test("(and (gt count 2) (lte count 3))"))
        assertEquals("1", test("(or off (not off))"))
        assertEquals("1", test("(gt \"10\" 9)"))
        assertEquals("0", test("(lt \"5 MB\" 9)"))
        assertEquals("1", test("(contains list 'y')"))
        assertEquals("1", test("(startsWith user.first \"A\")"))
        assertEquals("1", test("(match user.first \"^A.a$\")"))
        assertEquals("c-b-a", fill("{{join (split 'c b a' ' ') '-'}}"))
        assertEquals("3.00", fill("{{toFixed count 2}}"))
        assertEquals("c", fill("{{lookup user.langs 1}}"))
        assertEquals("{\n  \"first\": \"Ada\",\n  \"langs\": [\n    \"ml\",\n    \"c\"\n  ]\n}", fill("{{{json user}}}"))
        assertThrows(TemplateException::class.java) { fill("{{nope count}}") }
        assertEquals(setOf("nope", "again"), Template.parse("{{nope 1}}{{#if (again 2)}}{{/if}}{{eq 1 1}}{{plain}}").unknownHelpers(TEXT_HELPERS.keys))
    }

    @Test fun tagsOnLinesOfTheirOwnLeaveNoLine() {
        assertEquals("| a |\n| x |\n| y |\nend", fill("| a |\n{{#each list}}\n| {{this}} |\n{{/each}}\nend"))
        assertEquals("a-b", fill("a  {{~#if on~}}  -  {{~/if~}}  b"))
        assertEquals("  x\n", fill("  {{list.[0]}}\n"))
    }

    @Test fun partials() {
        assertEquals("Hi Ada!", fill("{{> hello user}}!", partials = mapOf("hello" to "Hi {{first}}")))
        assertEquals("Hi Bob", fill("{{> hello first='Bob'}}", partials = mapOf("hello" to "Hi {{first}}")))
        assertEquals("<x><y>", fill("{{#*inline \"item\"}}<{{this}}>{{/inline}}{{#each list}}{{> item}}{{/each}}"))
        assertEquals("else", fill("{{#> gone}}else{{/gone}}"))
    }

    @Test fun mistakesAreTold() {
        listOf("{{#if a}}", "{{/if}}", "{{#if a}}{{/each}}", "{{a", "{{(a}}", "{{else}}", "{{\"a}}", "{{!-- a").forEach { source ->
            assertThrows(source, TemplateException::class.java) { fill(source) }
        }
        assertEquals("", fill(""))
        assertEquals("a } b { c", fill("a } b { c"))
    }
}
