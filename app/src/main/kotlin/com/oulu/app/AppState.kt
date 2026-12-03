package com.oulu.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.oulu.core.eudic.EudicClient
import com.oulu.core.eudic.EudicError
import com.oulu.core.eudic.EudicLanguage
import com.oulu.core.dict.LookupResult
import com.oulu.core.dict.Translation
import com.oulu.core.dict.TranslationClient
import com.oulu.core.dict.TranslationProvider
import com.oulu.core.eudic.WordEntry
import com.oulu.core.eudic.WordList
import com.oulu.core.selection.isSingleWord
import com.oulu.core.selection.normalizeSelection
import com.oulu.core.storage.AppSettings
import com.oulu.core.storage.ProxySpec
import com.oulu.core.storage.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Progress of the translation shown inside the popup. */
sealed interface TranslationState {
    data object Idle : TranslationState
    data class Loading(val provider: TranslationProvider) : TranslationState
    data class Done(val translation: Translation) : TranslationState
    data class Error(val message: String) : TranslationState
}

/**
 * A pending selection awaiting the user's decision.
 *
 * [position] is the screen point of the mouse release, used to place the card.
 */
data class LookupPopup(
    val term: String,
    val position: java.awt.Point?,
) {
    /**
     * Screen bounds of the visible card, filled in by the popup window once it
     * knows its real size. The global mouse hook uses this to tell a click on
     * the card from a click elsewhere.
     */
    @Volatile
    var boundsOnScreen: java.awt.Rectangle? = null
}

/** Login / connection state shown by the UI. */
sealed interface SessionState {
    data object SignedOut : SessionState
    data object Connecting : SessionState
    data class SignedIn(val language: EudicLanguage, val lists: List<WordList>) : SessionState
    data class Failed(val message: String) : SessionState
}

/**
 * Single source of truth for the window. Owns settings, the API client and the
 * word-list cache; all mutation goes through the coroutine [scope] so Compose
 * observes consistent snapshots.
 */
class AppState(
    private val settingsStore: SettingsStore,
    private val scope: CoroutineScope,
    /** Where the bundled dictionary is extracted to. */
    private val dataDir: java.nio.file.Path? = null,
) {
    var settings by mutableStateOf(settingsStore.load())
        private set

    var session by mutableStateOf<SessionState>(SessionState.SignedOut)
        private set

    var words by mutableStateOf<List<WordEntry>>(emptyList())
        private set

    var loadingWords by mutableStateOf(false)
        private set

    var toast by mutableStateOf<String?>(null)
        private set

    /** Last captured selection, kept so the detail pane can show its context. */
    var lastSelection by mutableStateOf<String?>(null)
        private set

    /** Floating lookup card shown next to the cursor after a selection. */
    var popup by mutableStateOf<LookupPopup?>(null)
        private set

    /** Translation state of the current popup. */
    var translation by mutableStateOf<TranslationState>(TranslationState.Idle)
        private set

    private var translationClient: TranslationClient? = null

    private var client: EudicClient? = null
    /** Proxy the cached [client] was built with, to detect config changes. */
    private var clientProxy: ProxySpec? = null
    /** Authorization the cached [client] was built with. */
    private var clientAuth: String? = null

    val isSignedIn: Boolean get() = session is SessionState.SignedIn

    /** Word lists of the active session, for the popup's target picker. */
    val availableLists: List<WordList>
        get() = (session as? SessionState.SignedIn)?.lists.orEmpty()

    fun update(block: (AppSettings) -> AppSettings) {
        settings = block(settings)
        settingsStore.save(settings)
    }

    fun dismissToast() {
        toast = null
    }

    private fun show(message: String) {
        toast = message
    }

    /** Public entry point for one-off notifications from the UI layer. */
    fun notify(message: String) {
        toast = message
    }

    /** True while a diagnostic probe is in flight. */
    var testing by mutableStateOf(false)
        private set

    /** Result of the last [testConnection], shown in the settings screen. */
    var testResult by mutableStateOf<String?>(null)
        private set

    /**
     * Probes the API with the current settings and reports what actually
     * happened. Without this the only feedback was a login attempt whose
     * failure reason stayed invisible.
     */
    fun testConnection() {
        if (!settings.hasAuthorization) {
            testResult = "还没有填写授权码"
            return
        }
        testing = true
        testResult = null
        val auth = settings.authorization.trim()
        val proxy = settings.proxy
        val language = settings.eudicLanguage
        scope.launch {
            val probe = EudicClient(auth, proxy = proxy)
            val started = System.currentTimeMillis()
            try {
                val lists = probe.getCategories(language)
                val ms = System.currentTimeMillis() - started
                testResult = "连接正常（${ms}ms），共 ${lists.size} 个生词本"
            } catch (e: Exception) {
                testResult = e.friendlyMessage()
            } finally {
                testing = false
                runCatching { probe.close() }
            }
        }
    }

    /** Validates the authorization by listing word lists. */
    fun connect() {
        if (!settings.hasAuthorization) {
            session = SessionState.Failed("请先填写授权码（NIS 开头）")
            return
        }
        session = SessionState.Connecting
        val auth = settings.authorization.trim()
        val language = settings.eudicLanguage
        // The cached client must be rebuilt when either the authorization or
        // the proxy changed — otherwise switching accounts keeps sending the
        // previous token.
        if (clientProxy != settings.proxy || clientAuth != auth) {
            client?.close()
            client = null
            clientProxy = settings.proxy
            clientAuth = auth
        }
        scope.launch {
            val c = client ?: EudicClient(auth, proxy = settings.proxy).also { client = it }
            try {
                val lists = c.getCategories(language)
                session = SessionState.SignedIn(language, lists)
                val current = lists.firstOrNull { it.id == settings.categoryId } ?: lists.firstOrNull()
                if (current != null) {
                    update { it.copy(categoryId = current.id, categoryName = current.name) }
                }
                refreshWords()
            } catch (e: Exception) {
                // Log the raw failure as well: the friendly text hides the
                // cause, which made a silent login failure impossible to
                // diagnose from the outside.
                com.oulu.core.util.Log.error("Connect", "login failed", e)
                session = SessionState.Failed(e.friendlyMessage())
            }
        }
    }

    fun signOut() {
        client?.close()
        client = null
        clientProxy = null
        clientAuth = null
        session = SessionState.SignedOut
        words = emptyList()
    }

    fun selectCategory(list: WordList) {
        update { it.copy(categoryId = list.id, categoryName = list.name) }
        refreshWords()
    }

    fun refreshWords() {
        val c = client ?: return
        val language = settings.eudicLanguage
        val categoryId = settings.categoryId
        loadingWords = true
        scope.launch {
            try {
                words = c.getWords(language, categoryId)
            } catch (e: Exception) {
                show(e.friendlyMessage())
            } finally {
                loadingWords = false
            }
        }
    }

    /** Looks a word up in the user's list and optionally saves a new entry. */
    fun saveWord(raw: String, context: String?) {
        val term = normalizeSelection(raw) ?: run {
            show("没有取到有效文本")
            return
        }
        val c = client
        if (c == null) {
            show("请先登录")
            return
        }
        lastSelection = term
        val language = settings.eudicLanguage
        val categoryId = settings.categoryId
        scope.launch {
            try {
                c.addWord(
                    language = language,
                    word = term,
                    star = 1,
                    contextLine = context?.takeIf { it.isNotBlank() },
                    categoryIds = listOf(categoryId),
                )
                show("已加入「${settings.categoryName}」：$term")
                refreshWords()
            } catch (e: Exception) {
                show(e.friendlyMessage())
            }
        }
    }

    fun deleteWord(word: String) {
        val c = client ?: return
        val language = settings.eudicLanguage
        val categoryId = settings.categoryId
        scope.launch {
            try {
                c.deleteWords(language, categoryId, listOf(word))
                words = words.filterNot { it.word == word }
                show("已移除：$word")
            } catch (e: Exception) {
                show(e.friendlyMessage())
            }
        }
    }

    /**
     * Result of a selection capture: surface it in the popup so the user can
     * decide what to do.
     *
     * Deliberately does NOT write to the word list. A capture happens on every
     * mouse release anywhere on screen, so auto-saving turned every click —
     * including clicks on a delete button — into an inserted word.
     */
    fun onSelectionCaptured(text: String?, at: java.awt.Point? = null) {
        val term = text?.let { normalizeSelection(it) }
        lastSelection = term
        if (term == null) {
            // Most clicks select nothing; staying quiet keeps this invisible.
            com.oulu.core.util.Log.debug("Popup", "no usable selection, popup hidden")
            popup = null
            return
        }
        com.oulu.core.util.Log.info("Popup", "showing for term=$term at=$at")
        popup = LookupPopup(term = term, position = at)
        translation = TranslationState.Idle
        if (settings.autoTranslate && settings.showTranslation && isSingleWord(term)) {
            translatePopup()
        }
    }

    /**
     * Looks the popup term up with the configured provider.
     *
     * Only single words are looked up automatically: every provider in the list
     * is word- or phrase-oriented, and translating a whole dragged sentence
     * would send far more text than the user intended to share.
     */
    fun translatePopup() {
        val term = popup?.term ?: return
        if (translation is TranslationState.Loading) return
        val provider = TranslationProvider.fromId(settings.translationProvider)
        translation = TranslationState.Loading(provider)

        val client = translationClient ?: TranslationClient(settings.proxy, dataDir).also { translationClient = it }
        scope.launch {
            // A stale response must not overwrite a newer popup.
            val requestedFor = term
            val result = client.lookup(requestedFor, provider)
            if (popup?.term != requestedFor) return@launch
            translation = when (result) {
                is LookupResult.Found -> TranslationState.Done(result.translation)
                is LookupResult.Failed -> TranslationState.Error(result.message)
            }
        }
    }

    /** User confirmed the popup entry; this is the only write path. */
    /**
     * Closes the popup unless the press landed on the card itself.
     *
     * The press fires before Compose can deliver the click, so dismissing
     * unconditionally would remove the button from under the cursor and make
     * it impossible to ever hit "加入生词本".
     */
    fun dismissPopupUnlessPressInside(point: java.awt.Point?) {
        val bounds = popup?.boundsOnScreen
        com.oulu.core.util.Log.debug(
            "Popup",
            "press at $point, popup bounds=$bounds inside=${bounds != null && point != null && bounds.contains(point)}",
        )
        if (bounds != null && point != null && bounds.contains(point)) return
        popup = null
        translation = TranslationState.Idle
    }

    fun confirmSavePopup() {
        val term = popup?.term ?: return
        popup = null
        saveWord(term, context = null)
    }

    fun dismissPopup() {
        popup = null
        translation = TranslationState.Idle
    }
}

private fun Exception.friendlyMessage(): String {
    // Walk the cause chain: TLS failures arrive wrapped in ktor's own
    // exceptions, so the top-level type says nothing useful.
    val root = generateSequence(this as Throwable?) { it.cause }.last()
    val text = buildString {
        append(this@friendlyMessage.message ?: "")
        append(' ')
        append(root.message ?: "")
        append(' ')
        append(root::class.java.name)
    }
    val tls = text.contains("PKIX", ignoreCase = true) ||
        text.contains("certification path", ignoreCase = true) ||
        text.contains("CertPathValidator", ignoreCase = true) ||
        text.contains("SSLHandshake", ignoreCase = true) ||
        text.contains("CertPathBuilder", ignoreCase = true)

    return when {
        tls -> "无法验证 api.frdic.com 的 HTTPS 证书。这通常是网络里的代理或安全软件替换了证书。" +
            "请把它的根证书导入 JDK 的 cacerts，或改用不受拦截的网络。"

        this is EudicError.Unauthorized -> message ?: "授权失效，请重新获取授权码"
        this is EudicError.RateLimited -> message ?: "请求过于频繁，请稍后再试"
        this is EudicError.NotFound -> "未找到"
        this is EudicError.Network -> "网络异常：${root.message ?: message}"
        else -> message ?: root.message ?: this::class.simpleName ?: "未知错误"
    }
}
