package com.oulu.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.oulu.app.AppState

@Composable
fun SettingsScreen(state: AppState, onSignOut: () -> Unit) {
    var auth by remember { mutableStateOf(state.settings.authorization) }
    // Read the live palette instead of re-deriving it from the setting: under
    // "跟随系统" the mode alone does not say whether it is currently dark.
    val isDark = !MaterialTheme.colorScheme.surface.luminanceIsLight()

    // No header row here: the window title bar already shows "设置" and the
    // back action, so repeating them would cost a full band of height.
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp)) {
        SectionTitle("账号")
        OutlinedTextField(
            value = auth,
            onValueChange = { auth = it },
            label = { Text("授权码（NIS …）") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                state.update { it.copy(authorization = auth.trim()) }
                state.connect()
            }) { Text("保存并重新连接") }
            TextButton(onClick = onSignOut) { Text("退出登录") }
        }

        Spacer(Modifier.height(24.dp))
        HorizontalDivider()
        Spacer(Modifier.height(16.dp))

        SectionTitle("划词")

        // Target list: the popup and the main screen both write here, so it
        // belongs with the capture settings rather than in a section of its own.
        var listMenuOpen by remember { mutableStateOf(false) }
        Row(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("默认加入的生词本", style = MaterialTheme.typography.bodyMedium)
                Text(
                    if (state.isSignedIn) "取词后默认保存到这个词本" else "登录后可选择",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            androidx.compose.foundation.layout.Box {
                TextButton(onClick = { listMenuOpen = true }, enabled = state.isSignedIn) {
                    Text(
                        "${state.settings.categoryName} ▾",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (state.isSignedIn) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                androidx.compose.material3.DropdownMenu(
                    expanded = listMenuOpen,
                    onDismissRequest = { listMenuOpen = false },
                ) {
                    if (state.availableLists.isEmpty()) {
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text("没有可用的词本", style = MaterialTheme.typography.labelMedium) },
                            onClick = { listMenuOpen = false },
                        )
                    }
                    state.availableLists.forEach { list ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(list.name, style = MaterialTheme.typography.labelMedium) },
                            onClick = {
                                listMenuOpen = false
                                state.selectCategory(list)
                            },
                        )
                    }
                }
            }
        }

        ToggleRow(
            "鼠标选择后自动取词",
            "拖选文本后自动抓取，不需要按快捷键",
            state.settings.autoLookupOnSelect,
        ) { v -> state.update { it.copy(autoLookupOnSelect = v) } }
        ToggleRow(
            "启用全局快捷键",
            "当前：Ctrl+Alt+D",
            state.settings.hotkeyEnabled,
        ) { v -> state.update { it.copy(hotkeyEnabled = v) } }

        ToggleRow(
            "在浮窗中显示翻译",
            "关闭后浮窗只有加入生词本和取消",
            state.settings.showTranslation,
        ) { v -> state.update { it.copy(showTranslation = v) } }

        ToggleRow(
            "选中后自动查询",
            "拖选单词时立即查询，浮窗先出现再补上释义",
            state.settings.autoTranslate,
        ) { v -> state.update { it.copy(autoTranslate = v) } }

        // Provider picker: chips rather than a dropdown because there are only
        // three, and the label doubles as the source attribution.
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("翻译引擎", style = MaterialTheme.typography.bodyMedium)
                Text(
                    com.oulu.core.dict.TranslationProvider.fromId(state.settings.translationProvider).label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                com.oulu.core.dict.TranslationProvider.entries.forEach { provider ->
                    androidx.compose.material3.FilterChip(
                        selected = state.settings.translationProvider == provider.id,
                        enabled = state.settings.showTranslation,
                        onClick = { state.update { it.copy(translationProvider = provider.id) } },
                        label = { Text(provider.label, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        HorizontalDivider()
        Spacer(Modifier.height(16.dp))

        SectionTitle("网络")
        var proxyText by remember(state.settings.proxyUrl) {
            androidx.compose.runtime.mutableStateOf(state.settings.proxyUrl)
        }
        val resolvedProxy = state.settings.proxy
        OutlinedTextField(
            value = proxyText,
            onValueChange = {
                proxyText = it
                state.update { s -> s.copy(proxyUrl = it.trim()) }
            },
            label = { Text("代理地址") },
            placeholder = { Text("例如 http://127.0.0.1:17779") },
            singleLine = true,
            isError = proxyText.isNotBlank() && resolvedProxy == null,
            supportingText = {
                Text(
                    when {
                        proxyText.isBlank() -> "留空则直连"
                        resolvedProxy == null -> "格式无法识别，示例：http://127.0.0.1:17779"
                        else -> "当前：${resolvedProxy.type.uppercase()} ${resolvedProxy.host}:${resolvedProxy.port}"
                    },
                    style = MaterialTheme.typography.labelSmall,
                )
            },
            modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp),
        )
        Spacer(Modifier.height(8.dp))
        var bypassText by remember(state.settings.proxyBypass) {
            androidx.compose.runtime.mutableStateOf(state.settings.proxyBypass)
        }
        OutlinedTextField(
            value = bypassText,
            onValueChange = {
                bypassText = it
                state.update { s -> s.copy(proxyBypass = it.trim()) }
            },
            label = { Text("不走代理的地址") },
            placeholder = { Text("例如 localhost, *.corp.local") },
            singleLine = true,
            supportingText = {
                Text(
                    "逗号或空格分隔，支持 * 通配。localhost 与 127.0.0.1 始终直连。",
                    style = MaterialTheme.typography.labelSmall,
                )
            },
            modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp),
        )
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = { state.testConnection() },
                enabled = !state.testing,
            ) {
                if (state.testing) {
                    CircularProgressIndicator(
                        modifier = Modifier.height(14.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (state.testing) "测试中" else "测试连接")
            }
        }
        state.testResult?.let { result ->
            Spacer(Modifier.height(8.dp))
            Text(
                result,
                style = MaterialTheme.typography.labelSmall,
                color = if (result.startsWith("连接正常")) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
        }

        Spacer(Modifier.height(24.dp))
        HorizontalDivider()
        Spacer(Modifier.height(16.dp))

        SectionTitle("外观")
        Row(
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("主题", style = MaterialTheme.typography.bodyMedium)
                Text(
                    if (state.settings.themeMode == com.oulu.core.storage.ThemeMode.SYSTEM) {
                        "当前跟随系统"
                    } else {
                        "固定为${state.settings.themeMode.label}"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // Segmented control: three options are few enough that showing them
            // all beats hiding them behind a dropdown.
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                com.oulu.core.storage.ThemeMode.entries.forEach { mode ->
                    val selected = state.settings.themeMode == mode
                    androidx.compose.material3.FilterChip(
                        selected = selected,
                        onClick = { state.update { it.copy(theme = mode.id) } },
                        label = {
                            Text(
                                mode.label,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // Accent picker: a row of colour swatches reads faster than a dropdown
        // of names, and the choice only affects the accent hue.
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("强调色", style = MaterialTheme.typography.bodyMedium)
                Text(
                    AccentPalette.fromId(state.settings.accent).label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AccentPalette.entries.forEach { palette ->
                    val selected = AccentPalette.fromId(state.settings.accent) == palette
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .background(
                                if (state.settings.themeMode == com.oulu.core.storage.ThemeMode.LIGHT ||
                                    (state.settings.themeMode == com.oulu.core.storage.ThemeMode.SYSTEM && !isDark)
                                ) {
                                    androidx.compose.ui.graphics.Color(palette.lightAccent)
                                } else {
                                    androidx.compose.ui.graphics.Color(palette.darkAccent)
                                },
                            )
                            .border(
                                width = if (selected) 2.dp else 1.dp,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                },
                                shape = androidx.compose.foundation.shape.CircleShape,
                            )
                            .clickable { state.update { it.copy(accent = palette.id) } },
                    )
                }
            }
        }

        Spacer(Modifier.height(24.dp))
        HorizontalDivider()
        Spacer(Modifier.height(16.dp))

        SectionTitle("启动")
        val startup = remember { com.oulu.app.input.StartupRegistrar.status() }
        ToggleRow(
            "开机自动启动",
            if (startup.supported) startup.detail else "当前平台不支持自动启动",
            state.settings.launchAtStartup,
        ) { v ->
            val error = com.oulu.app.input.StartupRegistrar.setEnabled(v)
            if (error == null) {
                state.update { it.copy(launchAtStartup = v) }
            } else {
                state.notify(error)
            }
        }
        ToggleRow(
            "启动时显示主窗口",
            "关闭后启动只进托盘，从托盘菜单打开窗口",
            state.settings.showWindowOnStartup,
        ) { v -> state.update { it.copy(showWindowOnStartup = v) } }

        Spacer(Modifier.height(24.dp))
        HorizontalDivider()
        Spacer(Modifier.height(16.dp))
        SectionTitle("关于")
        Text(
            "数据来自欧路开放平台（api.frdic.com）。生词本写入受官方限流约束：30 次/分钟。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(16.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/**
 * Whether a colour reads as light.
 *
 * Used to pick the swatch variant that will be visible against the current
 * surfaces; deriving this from the mode is wrong under "跟随系统".
 */
private fun androidx.compose.ui.graphics.Color.luminanceIsLight(): Boolean {
    val l = 0.2126f * red + 0.7152f * green + 0.0722f * blue
    return l > 0.5f
}
