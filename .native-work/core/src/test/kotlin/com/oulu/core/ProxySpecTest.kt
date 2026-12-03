package com.oulu.core

import com.oulu.core.storage.AppSettings
import com.oulu.core.storage.ProxySpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProxySpecTest {

    @Test
    fun `blank config means direct connection`() {
        assertNull(ProxySpec.parse(""))
        assertNull(ProxySpec.parse("   "))
        assertNull(AppSettings().proxy)
    }

    @Test
    fun `parses scheme host and port`() {
        val p = ProxySpec.parse("http://127.0.0.1:17779")
        assertEquals("http", p?.type)
        assertEquals("127.0.0.1", p?.host)
        assertEquals(17779, p?.port)
        assertFalse(p!!.isSocks)
    }

    @Test
    fun `scheme is optional`() {
        val p = ProxySpec.parse("10.0.0.5:3128")
        assertEquals("http", p?.type)
        assertEquals("10.0.0.5", p?.host)
        assertEquals(3128, p?.port)
    }

    @Test
    fun `socks schemes select the socks type`() {
        for (scheme in listOf("socks", "socks5", "socks4", "SOCKS5")) {
            val p = ProxySpec.parse("$scheme://127.0.0.1:1080")
            assertEquals("socks", p?.type, "scheme=$scheme")
            assertTrue(p!!.isSocks, "scheme=$scheme")
        }
    }

    @Test
    fun `port falls back to the scheme default`() {
        assertEquals(8080, ProxySpec.parse("http://proxy.local")?.port)
        assertEquals(1080, ProxySpec.parse("socks5://proxy.local")?.port)
    }

    @Test
    fun `explicit port setting fills a missing port`() {
        assertEquals(8888, ProxySpec.parse("proxy.local", explicitPort = 8888)?.port)
        // An inline port still wins over the setting.
        assertEquals(3128, ProxySpec.parse("proxy.local:3128", explicitPort = 8888)?.port)
    }

    @Test
    fun `trailing slash and surrounding space are tolerated`() {
        val p = ProxySpec.parse("  http://127.0.0.1:17779/  ")
        assertEquals("127.0.0.1", p?.host)
        assertEquals(17779, p?.port)
    }

    @Test
    fun `garbage degrades to null instead of throwing`() {
        assertNull(ProxySpec.parse("http://"))
        assertNull(ProxySpec.parse("://:1"))
        assertNull(ProxySpec.parse("host:99999"))
        // An unparsable port must not silently become the scheme default.
        assertNull(ProxySpec.parse("host:not-a-port"))
    }

    @Test
    fun `ipv6 host keeps its brackets stripped`() {
        val p = ProxySpec.parse("http://[::1]:17779")
        assertEquals("::1", p?.host)
        assertEquals(17779, p?.port)
    }

    @Test
    fun `settings expose the parsed proxy`() {
        assertEquals(17779, AppSettings(proxyUrl = "http://127.0.0.1:17779").proxy?.port)
        assertNull(AppSettings(proxyUrl = "").proxy)
    }

    @Test
    fun `loopback always bypasses`() {
        val p = ProxySpec.parse("http://127.0.0.1:17779")!!
        assertTrue(p.bypasses("localhost"))
        assertTrue(p.bypasses("127.0.0.1"))
        assertTrue(p.bypasses("127.0.0.53"))
        assertTrue(p.bypasses("::1"))
        assertFalse(p.bypasses("api.frdic.com"))
    }

    @Test
    fun `explicit bypass entries match host and subdomains`() {
        val p = ProxySpec.parse("http://127.0.0.1:17779", bypass = "corp.local, 10.0.0.5")!!
        assertTrue(p.bypasses("corp.local"))
        assertTrue(p.bypasses("git.corp.local"))
        assertTrue(p.bypasses("10.0.0.5"))
        assertFalse(p.bypasses("notcorp.local"))
        assertFalse(p.bypasses("api.frdic.com"))
    }

    @Test
    fun `wildcard and leading dot forms`() {
        val star = ProxySpec.parse("http://p:8080", bypass = "*")!!
        assertTrue(star.bypasses("api.frdic.com"))

        val dot = ProxySpec.parse("http://p:8080", bypass = "*.internal")!!
        assertTrue(dot.bypasses("internal"))
        assertTrue(dot.bypasses("a.internal"))
        assertFalse(dot.bypasses("a.internalx"))

        val leading = ProxySpec.parse("http://p:8080", bypass = ".lan")!!
        assertTrue(leading.bypasses("host.lan"))
        assertFalse(leading.bypasses("host.lane"))
    }

    @Test
    fun `bypass entries tolerate ports and mixed separators`() {
        val p = ProxySpec.parse("http://p:8080", bypass = "a.com:443 b.com\tc.com\nd.com")!!
        assertTrue(p.bypasses("a.com"))
        assertTrue(p.bypasses("b.com"))
        assertTrue(p.bypasses("c.com"))
        assertTrue(p.bypasses("d.com"))
        assertFalse(p.bypasses("e.com"))
    }

    @Test
    fun `bypass matching is case and bracket insensitive`() {
        val p = ProxySpec.parse("http://p:8080", bypass = "Corp.LOCAL")!!
        assertTrue(p.bypasses("GIT.corp.local"))
        assertTrue(p.bypasses("[::1]"))
    }

    @Test
    fun `empty bypass leaves external hosts on the proxy`() {
        val p = ProxySpec.parse("http://127.0.0.1:17779")!!
        assertTrue(p.bypass.isEmpty())
        assertFalse(p.bypasses("api.frdic.com"))
    }

    @Test
    fun `settings forward the bypass list`() {
        val s = AppSettings(proxyUrl = "http://127.0.0.1:17779", proxyBypass = "corp.local")
        assertEquals(listOf("corp.local"), s.proxy?.bypass)
        assertTrue(s.proxy!!.bypasses("x.corp.local"))
    }
}
