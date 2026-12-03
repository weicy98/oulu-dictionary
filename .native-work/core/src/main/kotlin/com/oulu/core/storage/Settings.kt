package com.oulu.core.storage

import com.oulu.core.eudic.EudicLanguage
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path

@Serializable
data class AppSettings(
    /** Full authorization value from my.eudic.net/OpenAPI/Authorization, prefixed with "NIS ". */
    val authorization: String = "",
    val language: String = EudicLanguage.ENGLISH.code,
    /** Selected word list id; "0" is Eudic's default list. */
    val categoryId: String = "0",
    val categoryName: String = "默认生词本",
    /** Capture automatically when a drag or multi-click selection ends. */
    val autoLookupOnSelect: Boolean = true,
    /** Global shortcut that captures the current selection. */
    val hotkeyEnabled: Boolean = true,
    val hotkeyKeyCode: Int = java.awt.event.KeyEvent.VK_D,
    val hotkeyCtrl: Boolean = true,
    val hotkeyShift: Boolean = false,
    val hotkeyAlt: Boolean = true,
    /** Restore the clipboard after a capture. Disabling leaks selections into it. */
    val restoreClipboard: Boolean = true,
    val launchAtStartup: Boolean = false,
    /**
     * Theme choice: "system" follows the OS, "dark" / "light" pin one palette.
     * Stored as a string so an unknown future value degrades to following the
     * system instead of failing to deserialize.
     */
    val theme: String = ThemeMode.SYSTEM.id,
    /** Accent palette id; unknown values fall back to the neutral grey. */
    val accent: String = "mono",
    /** Provider used for lookups in the popup. */
    val translationProvider: String = "youdao",
    /**
     * Query the provider automatically when a popup opens.
     *
     * Off by default: the request adds latency to the popup and the user may
     * only want to save the word, in which case no network call is needed.
     */
    val autoTranslate: Boolean = false,
    /** Show a translate action in the popup at all. */
    val showTranslation: Boolean = true,
    /**
     * Whether the main window opens on launch.
     *
     * Default true — launching the app is an explicit user action, so it shows
     * its window. Turn it off to run purely as a tray/selection tool; the
     * window is then reachable from the tray menu.
     */
    val showWindowOnStartup: Boolean = true,
    /**
     * HTTP proxy for the API calls, e.g. "http://127.0.0.1:17779".
     * Empty means a direct connection. Needed when the network requires a
     * proxy: without one the TLS chain often fails, because whatever intercepts
     * the traffic presents a certificate the JDK does not trust.
     */
    val proxyUrl: String = "",
    /** Defaults to [proxyUrl]'s host so users rarely have to fill two fields. */
    val proxyPort: Int = 0,
    /**
     * Hosts that skip the proxy, in NO_PROXY notation: comma/space separated,
     * `*` wildcard at the start, optional `:port`.
     * Empty means "only the built-in defaults bypass", which are loopback and
     * the Eudic API's own host is *not* among them.
     */
    val proxyBypass: String = "",
) {
    val eudicLanguage: EudicLanguage
        get() = EudicLanguage.fromCode(language) ?: EudicLanguage.ENGLISH

    val hasAuthorization: Boolean get() = authorization.trim().length > 3

    val themeMode: ThemeMode get() = ThemeMode.fromId(theme)

    /** Normalised proxy spec, or null when no proxy is configured. */
    val proxy: ProxySpec? get() = ProxySpec.parse(proxyUrl, proxyPort, proxyBypass)
}

/** How the app picks between its dark and light palettes. */
enum class ThemeMode(val id: String, val label: String) {
    SYSTEM("system", "跟随系统"),
    DARK("dark", "深色"),
    LIGHT("light", "浅色"),
    ;

    companion object {
        fun fromId(id: String): ThemeMode = entries.firstOrNull { it.id == id } ?: SYSTEM
    }
}

/** A parsed proxy endpoint. [type] is one of http / socks. */
data class ProxySpec(
    val type: String,
    val host: String,
    val port: Int,
    /** Raw NO_PROXY-style bypass list, already split and lowercased. */
    val bypass: List<String> = emptyList(),
) {
    val isSocks: Boolean get() = type == "socks"

    /**
     * Whether [targetHost] should skip the proxy.
     *
     * Loopback always bypasses: routing 127.0.0.1 through a proxy that is
     * itself on 127.0.0.1 is never what the user means, and it breaks local
     * test servers. The configured [bypass] entries follow curl/NO_PROXY
     * rules — `*` matches everything, a leading `*.` or `.` matches suffixes,
     * a bare name matches that host and its subdomains.
     */
    fun bypasses(targetHost: String): Boolean {
        val host = targetHost.trim().lowercase().removeSurrounding("[", "]")
        if (host.isEmpty()) return true
        if (isLoopback(host)) return true

        for (raw in bypass) {
            // Entries may carry a :port suffix; the port never changes the
            // decision here because one proxy serves every port.
            val entry = stripPort(raw)
            if (entry.isEmpty()) continue
            when {
                entry == "*" -> return true
                entry.startsWith("*.") -> {
                    val suffix = entry.removePrefix("*.")
                    if (host == suffix || host.endsWith(".$suffix")) return true
                }
                entry.startsWith(".") -> {
                    val suffix = entry.removePrefix(".")
                    if (host == suffix || host.endsWith(".$suffix")) return true
                }
                host == entry || host.endsWith(".$entry") -> return true
            }
        }
        return false
    }

    companion object {
        private fun isLoopback(host: String): Boolean =
            host == "localhost" ||
                host == "::1" ||
                host == "0.0.0.0" ||
                host.startsWith("127.")

        /** Drops a trailing `:port`; IPv6 literals keep their colons. */
        private fun stripPort(entry: String): String {
            if (entry.startsWith("[")) return entry.removeSurrounding("[", "]").substringBeforeLast(']', entry)
            val colon = entry.lastIndexOf(':')
            if (colon <= 0) return entry
            // Only strip when the tail really is a port.
            return if (entry.substring(colon + 1).all { it.isDigit() }) entry.substring(0, colon) else entry
        }

        /**
         * Splits a NO_PROXY string. Accepts commas and whitespace as
         * separators, the way curl and the JVM's own `http.nonProxyHosts`
         * documentation describe it.
         */
        fun parseBypass(raw: String): List<String> =
            raw.split(',', ' ', '\t', '\n')
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }

        /**
         * Rejects the leftovers that survive a naive split — "://",
         * punctuation-only strings — so a malformed value degrades to a direct
         * connection instead of being handed to OkHttp as a hostname.
         */
        private fun isPlausibleHost(host: String): Boolean {
            if (host.isEmpty() || host.length > 253) return false
            val allowed = host.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' || it == ':' }
            if (!allowed) return false
            // Must contain at least one letter or digit.
            return host.any { it.isLetterOrDigit() }
        }

        /**
         * Accepts "host", "host:port", "http://host:port", "socks5://host:port"
         * and the same without an explicit port (defaulting per scheme).
         * Returns null for blank or unusable input rather than throwing, so a
         * typo degrades to a direct connection instead of breaking login.
         */
        fun parse(raw: String, explicitPort: Int = 0, bypass: String = ""): ProxySpec? {
            val text = raw.trim()
            if (text.isEmpty()) return null

            var scheme = "http"
            var rest = text
            val sep = text.indexOf("://")
            if (sep > 0) {
                scheme = text.substring(0, sep).lowercase()
                rest = text.substring(sep + 3)
            }
            rest = rest.trimEnd('/')
            if (rest.isEmpty()) return null

            val type = when (scheme) {
                "socks", "socks5", "socks4" -> "socks"
                else -> "http"
            }
            val defaultPort = if (type == "socks") 1080 else 8080

            val hostPart: String
            val portPart: String?
            val colon = rest.lastIndexOf(':')
            if (colon > 0 && rest.indexOf(']').let { it == -1 || colon > it }) {
                hostPart = rest.substring(0, colon)
                portPart = rest.substring(colon + 1)
            } else {
                hostPart = rest
                portPart = null
            }

            val host = hostPart.trim().removeSurrounding("[", "]")
            if (!isPlausibleHost(host)) return null

            // A present-but-unparsable port is a typo, not "use the default".
            val port = if (portPart != null) {
                portPart.toIntOrNull() ?: return null
            } else {
                explicitPort.takeIf { it in 1..65535 } ?: defaultPort
            }
            if (port !in 1..65535) return null

            return ProxySpec(type = type, host = host, port = port, bypass = parseBypass(bypass))
        }
    }
}

/** JSON-file backed settings store. The file lives next to the app data dir. */
class SettingsStore(private val file: Path) {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun load(): AppSettings = runCatching {
        if (Files.exists(file)) {
            json.decodeFromString<AppSettings>(Files.readString(file))
        } else {
            AppSettings()
        }
    }.getOrElse { AppSettings() }

    fun save(settings: AppSettings) {
        runCatching {
            Files.createDirectories(file.parent)
            Files.writeString(file, json.encodeToString(settings))
        }
    }
}
