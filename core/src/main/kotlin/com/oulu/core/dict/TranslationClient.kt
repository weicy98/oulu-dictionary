package com.oulu.core.dict

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import com.oulu.core.storage.ProxySpec

/**
 * Queries translation providers.
 *
 * All endpoints are key-less web APIs, so there is no credential handling and
 * no per-user quota to track. They are third-party services though: any of them
 * can change shape or start refusing traffic, which is why failures are reported
 * per provider instead of aborting the lookup chain.
 */
class TranslationClient(
    private val proxy: ProxySpec? = null,
    /** Extracted dictionary directory; the offline table is loaded from here. */
    private val dataDir: java.nio.file.Path? = null,
) : AutoCloseable {

    /** Opened lazily so the 40 MB table is never touched unless LOCAL is used. */
    private val localDictionary: LocalDictionary? by lazy {
        dataDir?.let { LocalDictionary.open(it) }
    }

    private val http = HttpClient(OkHttp) {
        expectSuccess = false
        install(HttpTimeout) {
            // Kept short: this runs while the user is waiting on a popup.
            requestTimeoutMillis = 8_000
            connectTimeoutMillis = 5_000
            socketTimeoutMillis = 8_000
        }
        val selector = proxy?.let { spec ->
            val addr = java.net.InetSocketAddress(spec.host, spec.port)
            val type = if (spec.isSocks) java.net.Proxy.Type.SOCKS else java.net.Proxy.Type.HTTP
            val via = java.net.Proxy(type, addr)
            object : java.net.ProxySelector() {
                override fun select(uri: java.net.URI?): List<java.net.Proxy> {
                    val host = uri?.host
                    return if (host.isNullOrBlank() || spec.bypasses(host)) {
                        listOf(java.net.Proxy.NO_PROXY)
                    } else {
                        listOf(via)
                    }
                }

                override fun connectFailed(uri: java.net.URI?, sa: java.net.SocketAddress?, ioe: java.io.IOException?) = Unit
            }
        }
        if (selector != null) engine { config { proxySelector(selector) } }
    }

    /**
     * Looks [term] up with [provider].
     *
     * Returns [LookupResult.Failed] rather than throwing: a lookup failure is
     * an expected condition (network, quota, unknown word) that the popup shows
     * inline, not an exceptional one.
     */
    suspend fun lookup(term: String, provider: TranslationProvider): LookupResult {
        val trimmed = term.trim()
        if (trimmed.isEmpty()) return LookupResult.Failed("没有可查询的内容")

        return try {
            if (provider == TranslationProvider.LOCAL) {
                val dict = localDictionary
                    ?: return LookupResult.Failed("本地词典不可用")
                val entry = dict.lookup(trimmed)
                    ?: return LookupResult.Failed("本地词典未收录「$trimmed」")
                return LookupResult.Found(
                    Translation(
                        term = trimmed,
                        phonetic = entry.phonetic,
                        definitions = entry.definitions,
                        provider = TranslationProvider.LOCAL,
                    ),
                )
            }
            val body = when (provider) {
                TranslationProvider.YOUDAO -> youdao(trimmed)
                TranslationProvider.DICTIONARY_API -> dictionaryApi(trimmed)
                TranslationProvider.MYMEMORY -> myMemory(trimmed)
                TranslationProvider.LOCAL -> error("handled above")
            }
            val parsed = when (provider) {
                TranslationProvider.YOUDAO -> TranslationParsers.youdao(trimmed, body)
                TranslationProvider.DICTIONARY_API -> TranslationParsers.dictionaryApi(trimmed, body)
                TranslationProvider.MYMEMORY -> TranslationParsers.myMemory(trimmed, body)
                TranslationProvider.LOCAL -> null
            }
            if (parsed == null) {
                LookupResult.Failed("${provider.label}没有返回释义")
            } else {
                LookupResult.Found(parsed)
            }
        } catch (e: Exception) {
            LookupResult.Failed("${provider.label}查询失败：${e.message ?: e::class.simpleName}")
        }
    }

    private suspend fun youdao(term: String): String {
        val resp = http.get("https://dict.youdao.com/suggest") {
            header("User-Agent", USER_AGENT)
            parameter("num", 1)
            parameter("doctype", "json")
            parameter("q", term)
        }
        return resp.textIfOk()
    }

    private suspend fun dictionaryApi(term: String): String {
        // Only single English words exist here; a phrase returns 404, which the
        // parser turns into "no definition" so the caller can try the next
        // provider.
        val resp = http.get("https://api.dictionaryapi.dev/api/v2/entries/en/$term") {
            header("User-Agent", USER_AGENT)
        }
        if (resp.status == HttpStatusCode.NotFound) return "[]"
        return resp.textIfOk()
    }

    private suspend fun myMemory(term: String): String {
        val resp = http.get("https://api.mymemory.translated.net/get") {
            header("User-Agent", USER_AGENT)
            parameter("q", term)
            parameter("langpair", "en|zh-CN")
        }
        return resp.textIfOk()
    }

    /** Reads the body, or throws so the caller reports a per-provider failure. */
    private suspend fun io.ktor.client.statement.HttpResponse.textIfOk(): String {
        if (status.value !in 200..299) {
            throw IllegalStateException("HTTP ${status.value}")
        }
        return bodyAsText()
    }

    override fun close() {
        runCatching { http.close() }
        runCatching { localDictionary?.close() }
    }

    private companion object {
        // Some of these endpoints reject the default ktor agent outright.
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
    }
}

