package com.oulu.core.eudic

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Supported Eudic apps; the `language` query/body parameter. */
enum class EudicLanguage(val code: String, val label: String) {
    ENGLISH("en", "欧路词典"),
    FRENCH("fr", "法语助手"),
    GERMAN("de", "德语助手"),
    SPANISH("es", "西语助手"),
    ;

    companion object {
        fun fromCode(code: String): EudicLanguage? = entries.firstOrNull { it.code.equals(code, true) }
    }
}

@Serializable
data class WordList(
    val id: String,
    val name: String,
    val language: String? = null,
    @SerialName("add_time") val addTime: String? = null,
)

@Serializable
data class WordEntry(
    val word: String,
    val phon: String? = null,
    val exp: String? = null,
    @SerialName("add_time") val addTime: String? = null,
    val star: Int? = null,
    @SerialName("context_line") val contextLine: String? = null,
    @SerialName("category_ids") val categoryIds: List<String>? = null,
)

@Serializable
data class Note(
    val word: String,
    val note: String,
    val language: String? = null,
    @SerialName("add_time") val addTime: String? = null,
)

@Serializable
data class Sentence(
    val sentence: String,
    val translation: String? = null,
    val note: String? = null,
    @SerialName("add_time") val addTime: String? = null,
)

@Serializable
data class Context(
    val src: String? = null,
    val trans: String? = null,
    @SerialName("word_in_context") val wordInContext: String? = null,
)

@Serializable
data class VocabEntry(
    val word: String,
    val exp: String? = null,
    @SerialName("add_time") val addTime: String? = null,
    val rating: Int? = null,
    val contexts: List<Context> = emptyList(),
)

/** Envelope used by list endpoints: `{data: [...], message: ""}`. */
@Serializable
data class ListEnvelope<T>(
    val data: List<T> = emptyList(),
    val message: String = "",
)

/** Envelope used by single-object endpoints (notes). */
@Serializable
data class ItemEnvelope<T>(
    val data: T? = null,
    val message: String = "",
)

sealed class EudicError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Unauthorized(message: String) : EudicError(message)
    class NotFound(message: String) : EudicError(message)
    class RateLimited(message: String) : EudicError(message)
    class BadRequest(message: String) : EudicError(message)
    class Server(message: String) : EudicError(message)
    class Network(message: String, cause: Throwable? = null) : EudicError(message, cause)
}
