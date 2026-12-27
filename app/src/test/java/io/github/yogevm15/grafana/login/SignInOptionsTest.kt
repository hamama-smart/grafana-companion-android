package io.github.yogevm15.grafana.login

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignInOptionsTest {
    private fun options(settings: String) = SignInOptions.of(JSONObject(settings))

    @Test
    fun `a new Grafana has a form and nothing else`() {
        val options = options("""{"disableLoginForm":false,"disableUserSignUp":true,"loginHint":"email or username","passwordHint":"password","oauth":{}}""")
        assertEquals(SignInOptions(), options)
        assertEquals("without any settings", SignInOptions(), options("{}"))
    }

    @Test
    fun `services come in Grafana's order, others after them`() {
        val options = options(
            """{"oauth":{"generic_oauth":{"name":"Keycloak","icon":"signin"},"zeta":{"name":""},"github":{"name":"GitHub"},"google":null},
               "samlEnabled":true,"samlName":"","disableLoginForm":true}""",
        )
        assertEquals(
            listOf("saml" to "SAML", "google" to "Google", "github" to "GitHub", "generic_oauth" to "Keycloak", "zeta" to "zeta"),
            options.providers.map { it.id to it.name },
        )
        assertFalse(options.hasForm)
        assertTrue("a switched off SAML isn't one", options("""{"samlEnabled":false,"samlName":"x"}""").providers.isEmpty())
    }

    @Test
    fun `what the owner of the server set up`() {
        val options = options(
            """{"loginHint":" staff number ","passwordHint":"windows password","disableUserSignUp":false,"ldapEnabled":true,"auth":{"disableLogin":true}}""",
        )
        assertEquals("staff number", options.userHint)
        assertEquals("windows password", options.passwordHint)
        assertTrue(options.canSignUp)
        assertTrue(options.hasForeignPasswords)
        assertFalse(options.canResetPassword)
        val codes = options("""{"auth":{"passwordlessEnabled":true}}""")
        assertTrue(codes.hasEmailCode)
        assertFalse(codes.hasForm)
    }

    @Test
    fun `finds the settings in a page of any age`() {
        val settings = """{"a":"} \" ' settings: {\"b\":1}","buildInfo":{"version":"9.5.21"},"list":[{"x":{}}],"loginError":"no"}"""
        val old = """<html><script nonce="">window.grafanaBootData = {
            user: {"name":"x"},
            settings: $settings,
            navTree: [{"id":"home"}], themePaths: { light: 'a.css' } };</script></html>"""
        assertEquals("no", SignInOptions.settingsIn(old)!!.getString("loginError"))
        assertEquals("9.5.21", SignInOptions.settingsIn(old)!!.getJSONObject("buildInfo").getString("version"))
        val quoted = """<script>window.grafanaBootData={"user":{},"settings":$settings}</script>"""
        assertEquals("no", SignInOptions.settingsIn(quoted)!!.getString("loginError"))
        assertEquals("no", SignInOptions.settingsIn("""{"user":{},"settings":$settings}""")!!.getString("loginError"))
    }

    @Test
    fun `odd answers have no settings`() {
        listOf(
            "", "{", "{}", "[]", "<html>Sign in with Okta</html>", """<script>x = { settings: {"a":1} }</script>""",
            """<script>window.grafanaBootData = { settings: {"a":{"b":1} </script>""",
            """<script>window.grafanaBootData = { settings: load() }</script>""", """<script>window.grafanaBootData = { settings: {"a":"\""",
        ).forEach { assertNull(it, SignInOptions.settingsIn(it)) }
    }

    @Test
    fun `a hostile server can't flood the screen`() {
        val long = "x".repeat(100_000)
        val many = (1..5_000).joinToString(",") { """"p$it":{"name":"$long"}""".takeIf { _ -> it < 5 } ?: """"p$it":{}""" }
        val options = options("""{"oauth":{$many},"loginHint":"$long","passwordHint":"$long"}""")
        assertTrue(options.providers.size <= 20)
        assertTrue((options.providers.map { it.name } + options.userHint!! + options.passwordHint!!).all { it.length <= 101 })
    }
}
