package com.oulu.core.eudic

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import com.oulu.core.storage.ProxySpec
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Client for the Eudic OpenAPI (`https://api.frdic.com/api/open/v1`).
 *
 * Auth: pass the full authorization value from
 * https://my.eudic.net/OpenAPI/Authorization (already prefixed with `NIS `).
 *
 * Rate limits (per Eudic docs): 30 req/min, 500 req/30min. Exceeding them can
 * suspend access for 1h / 24h respectively, so callers should serialize writes.
 */
class EudicClient(
    private val authorization: String,
    private val baseUrl: String = DEFAULT_BASE_URL,
    /** Optional proxy; see [ProxySpec]. Null means connect directly. */
    private val proxy: ProxySpec? = null,
) : AutoCloseable {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = false
    }

    private val http = HttpClient(OkHttp) {
        expectSuccess = false
        install(ContentNegotiation) { json(json) }
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 10_000
            socketTimeoutMillis = 20_000
        }
        // Route through the configured proxy. Without this a network that
        // requires a proxy fails TLS with PKIX, because the intercepted
        // certificate chain is not trusted by the JDK.
        //
        // A ProxySelector rather than `proxy =`: a single fixed proxy applies
        // to every host, which makes NO_PROXY-style bypassing impossible.
        //
        // Captured into a local first: inside `engine { config { … } }` the
        // identifier `proxy` resolves to ktor's own mutable property, which
        // shadows the constructor parameter.
        val selector = proxy?.let { spec -> proxySelectorFor(spec) }
        if (selector != null) {
            engine { config { proxySelector(selector) } }
        }
    }

    /**
     * Builds a [java.net.ProxySelector] honouring [ProxySpec.bypasses].
     *
     * Returning `NO_PROXY` from [select] is how OkHttp is told to connect
     * directly; returning an empty list would be treated as "unreachable".
     */
    private fun proxySelectorFor(spec: ProxySpec): java.net.ProxySelector {
        val address = java.net.InetSocketAddress(spec.host, spec.port)
        val type = if (spec.isSocks) java.net.Proxy.Type.SOCKS else java.net.Proxy.Type.HTTP
        val viaProxy = java.net.Proxy(type, address)

        return object : java.net.ProxySelector() {
            override fun select(uri: java.net.URI?): List<java.net.Proxy> {
                val host = uri?.host
                if (host.isNullOrBlank() || spec.bypasses(host)) {
                    return listOf(java.net.Proxy.NO_PROXY)
                }
                return listOf(viaProxy)
            }

            override fun connectFailed(
                uri: java.net.URI?,
                sa: java.net.SocketAddress?,
                ioe: java.io.IOException?,
            ) = Unit
        }
    }

    // ---------- categories (word lists) ----------

    suspend fun getCategories(language: EudicLanguage): List<WordList> {
        val resp = http.get("$baseUrl/studylist/category") {
            auth()
            parameter("language", language.code)
        }
        return resp.requireList<WordList>()
    }

    suspend fun createCategory(language: EudicLanguage, name: String): WordList? {
        val resp = http.post("$baseUrl/studylist/category") {
            auth()
            contentType(ContentType.Application.Json)
            setBody(CategoryBody(language = language.code, name = name))
        }
        resp.requireSuccess()
        return resp.decodeOrNull<WordList>()
    }

    suspend fun renameCategory(language: EudicLanguage, id: String, name: String) {
        val resp = http.patch("$baseUrl/studylist/category") {
            auth()
            contentType(ContentType.Application.Json)
            setBody(RenameCategoryBody(id = id, language = language.code, name = name))
        }
        resp.requireSuccess()
    }

    suspend fun deleteCategory(language: EudicLanguage, id: String) {
        val resp = http.delete("$baseUrl/studylist/category") {
            auth()
            contentType(ContentType.Application.Json)
            setBody(DeleteCategoryBody(id = id, language = language.code))
        }
        resp.requireSuccess()
    }

    // ---------- words ----------

    suspend fun getWords(
        language: EudicLanguage,
        categoryId: String,
        page: Int = 0,
        pageSize: Int = 100,
    ): List<WordEntry> {
        val resp = http.get("$baseUrl/studylist/words") {
            auth()
            parameter("language", language.code)
            parameter("category_id", categoryId)
            parameter("page", page.coerceIn(0, 50))
            parameter("page_size", pageSize.coerceIn(1, 100))
        }
        return resp.requireList<WordEntry>()
    }

    suspend fun addWord(
        language: EudicLanguage,
        word: String,
        star: Int = 1,
        contextLine: String? = null,
        categoryIds: List<String>? = null,
    ) {
        val resp = http.post("$baseUrl/studylist/word") {
            auth()
            contentType(ContentType.Application.Json)
            setBody(
                AddWordBody(
                    language = language.code,
                    word = word,
                    star = star.coerceIn(1, 5),
                    contextLine = contextLine,
                    categoryIds = categoryIds,
                )
            )
        }
        resp.requireSuccess()
    }

    suspend fun addWords(language: EudicLanguage, categoryId: String, words: List<String>) {
        if (words.isEmpty()) return
        val resp = http.post("$baseUrl/studylist/words") {
            auth()
            contentType(ContentType.Application.Json)
            setBody(AddWordsBody(language = language.code, categoryId = categoryId, words = words))
        }
        resp.requireSuccess()
    }

    suspend fun deleteWords(language: EudicLanguage, categoryId: String, words: List<String>) {
        if (words.isEmpty()) return
        val resp = http.delete("$baseUrl/studylist/words") {
            auth()
            contentType(ContentType.Application.Json)
            setBody(AddWordsBody(language = language.code, categoryId = categoryId, words = words))
        }
        resp.requireSuccess()
    }

    /** Returns the word if present in the user's study list, null when absent (HTTP 404). */
    suspend fun getWord(language: EudicLanguage, word: String): WordEntry? {
        val resp = http.get("$baseUrl/studylist/word") {
            auth()
            parameter("language", language.code)
            parameter("word", word)
        }
        return when (resp.status) {
            HttpStatusCode.OK -> resp.decodeOrNull<WordEntry>()
            HttpStatusCode.NotFound -> null
            else -> resp.throwForStatus()
        }
    }

    // ---------- notes ----------

    suspend fun getNotes(
        language: EudicLanguage,
        page: Int = 0,
        pageSize: Int = 100,
    ): List<Note> {
        val resp = http.get("$baseUrl/studylist/notes") {
            auth()
            parameter("language", language.code)
            parameter("page", page.coerceIn(0, 50))
            parameter("page_size", pageSize.coerceIn(1, 100))
        }
        return resp.requireList<Note>()
    }

    suspend fun getNote(language: EudicLanguage, word: String): Note? {
        val resp = http.get("$baseUrl/studylist/note") {
            auth()
            parameter("language", language.code)
            parameter("word", word)
        }
        return when (resp.status) {
            HttpStatusCode.OK -> resp.decodeItem<Note>()
            HttpStatusCode.NotFound -> null
            else -> resp.throwForStatus()
        }
    }

    suspend fun saveNote(language: EudicLanguage, word: String, note: String) {
        val resp = http.post("$baseUrl/studylist/note") {
            auth()
            contentType(ContentType.Application.Json)
            setBody(NoteBody(language = language.code, word = word, note = note))
        }
        resp.requireSuccess()
    }

    suspend fun deleteNote(language: EudicLanguage, word: String) {
        val resp = http.delete("$baseUrl/studylist/note") {
            auth()
            contentType(ContentType.Application.Json)
            setBody(NoteKeyBody(language = language.code, word = word))
        }
        resp.requireSuccess()
    }

    // ---------- sentences / vocab corpus ----------

    suspend fun getSentences(
        language: EudicLanguage,
        page: Int = 0,
        pageSize: Int = 100,
    ): List<Sentence> {
        val resp = http.get("$baseUrl/studylist/sentences") {
            auth()
            parameter("language", language.code)
            parameter("page", page.coerceIn(0, 50))
            parameter("page_size", pageSize.coerceIn(1, 100))
        }
        return resp.requireList<Sentence>()
    }

    suspend fun getVocabEntries(
        language: EudicLanguage,
        recentDays: Int = 0,
        favorited: Boolean? = null,
        page: Int = 0,
        pageSize: Int = 100,
    ): List<VocabEntry> {
        val resp = http.get("$baseUrl/studylist/vocab_entries") {
            auth()
            parameter("language", language.code)
            if (recentDays > 0) parameter("recent_days", recentDays)
            favorited?.let { parameter("is_favorited", it) }
            parameter("page", page.coerceIn(0, 50))
            parameter("page_size", pageSize.coerceIn(1, 100))
        }
        return resp.requireList<VocabEntry>()
    }

    override fun close() {
        http.close()
    }

    // ---------- plumbing ----------

    private fun io.ktor.client.request.HttpRequestBuilder.auth() {
        header("Authorization", authorization)
    }

    private suspend inline fun <reified T> HttpResponse.requireList(): List<T> {
        if (status != HttpStatusCode.OK) throwForStatus()
        return decodeEnvelope<T>()?.data ?: emptyList()
    }

    private suspend inline fun <reified T> HttpResponse.decodeEnvelope(): ListEnvelope<T>? =
        runCatching { body<ListEnvelope<T>>() }.getOrNull()

    private suspend inline fun <reified T> HttpResponse.decodeOrNull(): T? =
        runCatching { body<T>() }.getOrNull()

    private suspend inline fun <reified T> HttpResponse.decodeItem(): T? =
        runCatching { body<ItemEnvelope<T>>().data }.getOrNull()

    private suspend fun HttpResponse.requireSuccess() {
        when (status) {
            HttpStatusCode.OK, HttpStatusCode.Created, HttpStatusCode.NoContent -> return
            else -> throwForStatus()
        }
    }

    private suspend fun HttpResponse.throwForStatus(): Nothing {
        val text = runCatching { bodyAsText() }.getOrNull().orEmpty()
        val detail = text.take(300).ifBlank { "（无响应体）" }
        throw when (status) {
            HttpStatusCode.Unauthorized -> EudicError.Unauthorized("授权失效，请检查 NIS 授权码")

            HttpStatusCode.NotFound -> EudicError.NotFound("资源不存在")

            // 403 is overloaded: the API returns it both for a quota breach and
            // for a token that exists but is not allowed to do this. Reporting
            // it as rate limiting sent the user into a retry loop for what is
            // really a credential problem, so the body decides.
            HttpStatusCode.Forbidden -> {
                val quota = detail.contains("frequent", true) ||
                    detail.contains("limit", true) ||
                    detail.contains("exceed", true) ||
                    detail.contains("频繁", false) ||
                    detail.contains("限制", false)
                if (quota) {
                    EudicError.RateLimited("请求过于频繁，请稍后重试（官方限制 30 次/分钟）")
                } else {
                    EudicError.Unauthorized(
                        "接口拒绝访问（HTTP 403）。授权码可能无效、已过期，或没有被开放平台接口的权限。" +
                            if (detail.isNotBlank() && detail != "（无响应体）") " 服务返回：$detail" else "",
                    )
                }
            }

            HttpStatusCode.TooManyRequests ->
                EudicError.RateLimited("请求过于频繁，请稍后重试（官方限制 30 次/分钟）")

            HttpStatusCode.BadRequest -> EudicError.BadRequest("参数错误：$detail")
            else -> EudicError.Server("服务异常 HTTP ${status.value}：$detail")
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.frdic.com/api/open/v1"
    }
}

@Serializable
private data class CategoryBody(val language: String, val name: String)

@Serializable
private data class RenameCategoryBody(val id: String, val language: String, val name: String)

@Serializable
private data class DeleteCategoryBody(val id: String, val language: String)

@Serializable
private data class AddWordBody(
    val language: String,
    val word: String,
    val star: Int,
    @kotlinx.serialization.SerialName("context_line") val contextLine: String? = null,
    @kotlinx.serialization.SerialName("category_ids") val categoryIds: List<String>? = null,
)

@Serializable
private data class AddWordsBody(
    val language: String,
    @kotlinx.serialization.SerialName("category_id") val categoryId: String,
    val words: List<String>,
)

@Serializable
private data class NoteBody(val language: String, val word: String, val note: String)

@Serializable
private data class NoteKeyBody(val language: String, val word: String)
