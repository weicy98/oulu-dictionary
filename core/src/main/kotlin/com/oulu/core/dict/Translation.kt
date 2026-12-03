package com.oulu.core.dict

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A translated term.
 *
 * [definitions] are dictionary-style senses when the provider has them, which
 * reads far better than a single machine-translated phrase: "n. 意外发现美好事物的
 * 运气" beats "意外发现".
 */
data class Translation(
    val term: String,
    /** Phonetic transcription, e.g. "/ˌserənˈdɪpəti/". */
    val phonetic: String? = null,
    val definitions: List<String> = emptyList(),
    /** Provider id, shown so the user knows where a result came from. */
    val provider: TranslationProvider,
)

/**
 * Lookup backends.
 *
 * Only endpoints verified to answer without a key are listed. Two popular
 * options were measured and rejected: the Google `translate_a/single` endpoint
 * now serves an anti-bot interstitial, and LibreTranslate's public instances
 * return 400/301. See the provider tests for the exact behaviour relied on.
 */
enum class TranslationProvider(
    val id: String,
    val label: String,
    /** Whether the provider is useful for a single English word only. */
    val wordOnly: Boolean,
) {
    /**
     * Bundled ECDICT database: no network, no quota, ~1ms per lookup.
     *
     * Listed first so the offline path is the default; a learner looking up a
     * word should not need connectivity for it.
     */
    LOCAL("local", "本地词典", false),

    /** NetEase Youdao's dictionary API: fast, real dictionary senses. */
    YOUDAO("youdao", "有道词典", false),

    /** dictionaryapi.dev: English definitions and phonetics. */
    DICTIONARY_API("dictionaryapi", "英文释义", false),

    /** MyMemory translation memory. Slow but covers any language pair. */
    MYMEMORY("mymemory", "MyMemory 翻译", false),

    ;

    companion object {
        fun fromId(id: String): TranslationProvider = entries.firstOrNull { it.id == id } ?: LOCAL
    }
}

/** Outcome of a lookup, including the reason when nothing was found. */
sealed interface LookupResult {
    data class Found(val translation: Translation) : LookupResult
    data class Failed(val message: String) : LookupResult
}

/** Parsers for each provider's response shape. Kept separate to unit test. */
internal object TranslationParsers {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * Youdao `suggest` returns
     * `{"data":{"entries":[{"entry":"…","explain":"n. …"}]}}`.
     * Only the first entry is used: further entries are usually loose
     * suggestions rather than the word the user selected.
     */
    fun youdao(term: String, body: String): Translation? = runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        val entries = root["data"]?.jsonObject?.get("entries")?.jsonArray ?: return null
        val first = entries.firstOrNull()?.jsonObject ?: return null
        val explain = first["explain"]?.jsonPrimitive?.contentOrNullClean() ?: return null
        if (explain.isBlank()) return null
        // The API sometimes returns several senses in one line separated by
        // "；" — split them so the popup can list them individually.
        val definitions = explain
            .split('；', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(explain.trim()) }
        Translation(
            term = term,
            definitions = definitions,
            provider = TranslationProvider.YOUDAO,
        )
    }.getOrNull()

    /**
     * dictionaryapi.dev returns an array of entries; `phonetic` and the first
     * few part-of-speech definitions are what the popup needs.
     */
    fun dictionaryApi(term: String, body: String): Translation? = runCatching {
        val arr = json.parseToJsonElement(body).jsonArray
        if (arr.isEmpty()) return null
        val entry = arr.first().jsonObject
        val phonetic = entry["phonetic"]?.jsonPrimitive?.contentOrNullClean()
            ?: entry["phonetics"]?.jsonArray
                ?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNullClean() }
                ?.firstOrNull { it.isNotBlank() }

        val definitions = mutableListOf<String>()
        entry["meanings"]?.jsonArray?.forEach { meaningEl ->
            val meaning = meaningEl as? JsonObject ?: return@forEach
            val pos = meaning["partOfSpeech"]?.jsonPrimitive?.contentOrNullClean()
            meaning["definitions"]?.jsonArray?.firstOrNull()?.let { defEl ->
                val def = (defEl as? JsonObject)?.get("definition")?.jsonPrimitive?.contentOrNullClean()
                if (!def.isNullOrBlank()) {
                    definitions += if (pos.isNullOrBlank()) def else "($pos) $def"
                }
            }
        }
        if (definitions.isEmpty()) return null
        Translation(
            term = term,
            phonetic = phonetic?.takeIf { it.isNotBlank() },
            definitions = definitions.take(4),
            provider = TranslationProvider.DICTIONARY_API,
        )
    }.getOrNull()

    /** MyMemory returns `{"responseData":{"translatedText":"…"}}`. */
    fun myMemory(term: String, body: String): Translation? = runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        val text = root["responseData"]?.jsonObject?.get("translatedText")
            ?.jsonPrimitive?.contentOrNullClean() ?: return null
        if (text.isBlank()) return null
        Translation(
            term = term,
            definitions = listOf(text.trim()),
            provider = TranslationProvider.MYMEMORY,
        )
    }.getOrNull()
}

/**
 * `content` can be JSON `null`; `jsonPrimitive.content` would then be the
 * literal string "null", which is worse than treating it as absent.
 */
private fun kotlinx.serialization.json.JsonPrimitive.contentOrNullClean(): String? {
    if (this is kotlinx.serialization.json.JsonNull) return null
    val c = runCatching { content }.getOrNull() ?: return null
    return c.takeUnless { it.equals("null", ignoreCase = true) }
}

@Suppress("unused")
private fun unusedJsonArrayMarker(a: JsonArray) = a
