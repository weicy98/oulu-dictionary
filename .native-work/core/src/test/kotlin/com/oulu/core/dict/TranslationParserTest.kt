package com.oulu.core.dict

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Parser tests use response bodies shaped exactly like the live services, so a
 * change in their format shows up as a failing test rather than an empty popup.
 */
class TranslationParserTest {

    private val youdaoSingle = """
        {"result":{"msg":"success","code":200},
         "data":{"entries":[{"explain":"n. 意外发现美好事物的运气，机缘巧合","entry":"serendipity"}],
         "query":"serendipity","language":"en","type":"dict"}}
    """.trimIndent()

    private val youdaoPhrase = """
        {"result":{"msg":"success","code":200},
         "data":{"entries":[{"explain":"v. 放弃，停止；认输，投降；让出","entry":"give up"}],
         "query":"give up","language":"en","type":"dict"}}
    """.trimIndent()

    @Test
    fun `youdao single entry is parsed`() {
        val t = TranslationParsers.youdao("serendipity", youdaoSingle)
        assertNotNull(t)
        assertEquals(TranslationProvider.YOUDAO, t.provider)
        assertEquals("serendipity", t.term)
        assertTrue(t.definitions.isNotEmpty())
        assertTrue(t.definitions.first().contains("意外发现"))
    }

    @Test
    fun `youdao splits multi-sense strings`() {
        val t = TranslationParsers.youdao("give up", youdaoPhrase)
        assertNotNull(t)
        assertTrue(t.definitions.size >= 2, "expected several senses, got ${t.definitions}")
        assertTrue(t.definitions.all { it.isNotBlank() })
    }

    @Test
    fun `youdao tolerates empty and malformed bodies`() {
        assertNull(TranslationParsers.youdao("x", """{"data":{"entries":[]}}"""))
        assertNull(TranslationParsers.youdao("x", """{"data":null}"""))
        assertNull(TranslationParsers.youdao("x", "not json at all"))
    }

    @Test
    fun `dictionary api extracts phonetic and senses`() {
        val body = """
            [{"word":"test","phonetic":"/test/",
              "phonetics":[{"text":"/test/"}],
              "meanings":[{"partOfSpeech":"noun",
                           "definitions":[{"definition":"a procedure intended to establish quality"}]},
                          {"partOfSpeech":"verb",
                           "definitions":[{"definition":"take measures to check something"}]}]}]
        """.trimIndent()
        val t = TranslationParsers.dictionaryApi("test", body)
        assertNotNull(t)
        assertEquals("/test/", t.phonetic)
        assertEquals(2, t.definitions.size)
        assertTrue(t.definitions[0].startsWith("(noun)"))
        assertTrue(t.definitions[1].startsWith("(verb)"))
    }

    @Test
    fun `dictionary api returns null when nothing is defined`() {
        assertNull(TranslationParsers.dictionaryApi("x", "[]"))
        assertNull(TranslationParsers.dictionaryApi("x", """[{"word":"x"}]"""))
    }

    @Test
    fun `mymemory parses translated text`() {
        val body = """{"responseData":{"translatedText":"意外发现","match":0.98},"responseStatus":200}"""
        val t = TranslationParsers.myMemory("serendipity", body)
        assertNotNull(t)
        assertEquals(listOf("意外发现"), t.definitions)
    }

    @Test
    fun `mymemory rejects the literal null string`() {
        // JSON null would otherwise be read as the four-character string "null".
        assertNull(TranslationParsers.myMemory("x", """{"responseData":{"translatedText":null}}"""))
    }

    @Test
    fun `provider ids round trip and fall back`() {
        TranslationProvider.entries.forEach {
            assertEquals(it, TranslationProvider.fromId(it.id))
        }
        assertEquals(TranslationProvider.YOUDAO, TranslationProvider.fromId("nope"))
    }
}
