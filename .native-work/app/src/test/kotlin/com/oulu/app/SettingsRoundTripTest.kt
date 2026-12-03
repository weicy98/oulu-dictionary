package com.oulu.app

import com.oulu.core.eudic.EudicLanguage
import com.oulu.core.storage.AppSettings
import com.oulu.core.storage.SettingsStore
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsRoundTripTest {

    private val dir = Files.createTempDirectory("oulu-test")
    private val file = dir.resolve("settings.json")

    @AfterTest
    fun cleanup() {
        Files.walk(dir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
    }

    @Test
    fun `defaults are safe when file does not exist`() {
        val s = SettingsStore(file).load()
        assertFalse(s.hasAuthorization)
        assertEquals("0", s.categoryId)
        assertTrue(s.autoLookupOnSelect)
        assertTrue(s.restoreClipboard)
        assertFalse(s.launchAtStartup)
    }

    @Test
    fun `settings survive a write read cycle`() {
        val store = SettingsStore(file)
        val original = AppSettings(
            authorization = "NIS abc123",
            language = EudicLanguage.GERMAN.code,
            categoryId = "42",
            categoryName = "阅读积累",
            autoLookupOnSelect = false,
            launchAtStartup = true,
        )
        store.save(original)
        assertEquals(original, store.load())
    }

    @Test
    fun `corrupt file falls back to defaults`() {
        Files.createDirectories(file.parent)
        Files.writeString(file, "{not valid json")
        val s = SettingsStore(file).load()
        assertFalse(s.hasAuthorization)
    }

    @Test
    fun `authorization detection ignores whitespace`() {
        assertFalse(AppSettings(authorization = "   ").hasAuthorization)
        assertTrue(AppSettings(authorization = "NIS x").hasAuthorization)
    }

    @Test
    fun `window shows on startup by default`() {
        assertTrue(SettingsStore(file).load().showWindowOnStartup)
        assertTrue(AppSettings().showWindowOnStartup)
    }

    @Test
    fun `startup visibility survives a write read cycle`() {
        val store = SettingsStore(file)
        store.save(AppSettings(showWindowOnStartup = false))
        assertFalse(store.load().showWindowOnStartup)
    }

    @Test
    fun `settings written before the field existed still load`() {
        // A file produced by an older build has no showWindowOnStartup key;
        // ignoreUnknownKeys + a default keep it readable instead of resetting
        // the whole profile.
        Files.createDirectories(file.parent)
        Files.writeString(file, """{"authorization":"NIS old","categoryId":"7"}""")
        val loaded = SettingsStore(file).load()
        assertEquals("NIS old", loaded.authorization)
        assertEquals("7", loaded.categoryId)
        assertTrue(loaded.showWindowOnStartup)
    }

    @Test
    fun `unknown language code falls back to english`() {
        assertEquals(EudicLanguage.ENGLISH, AppSettings(language = "xx").eudicLanguage)
        assertEquals(EudicLanguage.GERMAN, AppSettings(language = "de").eudicLanguage)
    }
}
