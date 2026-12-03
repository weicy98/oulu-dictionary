package com.oulu.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.oulu.app.SessionState
import com.oulu.core.storage.ProxySpec
import com.oulu.app.util.copyToClipboard
import com.oulu.app.util.openUrl

private const val AUTHORIZATION_URL = "https://my.eudic.net/OpenAPI/Authorization"

@Composable
fun SignInScreen(
    session: SessionState,
    initialAuthorization: String,
    initialProxy: String,
    initialBypass: String,
    proxySpec: ProxySpec?,
    onProxyChange: (String) -> Unit,
    onBypassChange: (String) -> Unit,
    onConnect: (String) -> Unit,
) {
    var auth by remember { mutableStateOf(initialAuthorization) }
    var copied by remember { mutableStateOf(false) }
    var proxyText by remember { mutableStateOf(initialProxy) }
    var bypassText by remember { mutableStateOf(initialBypass) }
    // Proxy settings are an installation-time concern, not part of the daily
    // login flow, so the section stays collapsed once it has been filled in.
    // It opens by itself only when a connection actually failed — that is when
    // the setting is likely to be the cause.
    var showProxy by remember { mutableStateOf(false) }
    val connecting = session is SessionState.Connecting
    val failed = session is SessionState.Failed

    LaunchedEffect(failed) {
        if (failed) showProxy = true
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("欧路生词本", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "粘贴你的开放平台授权码，即可查看和整理自己的生词。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Kept immediately below the subtitle: this is the one element that
        // must never fall out of view, and the proxy section auto-expands on
        // failure, which is what used to push it off-screen.
        if (session is SessionState.Failed) {
            Spacer(Modifier.height(16.dp))
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
            ) {
                Text(
                    session.message,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
        Spacer(Modifier.height(16.dp))

        OutlinedTextField(
            value = auth,
            onValueChange = { auth = it },
            label = { Text("授权码（以 NIS 开头）") },
            singleLine = true,
            enabled = !connecting,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        // The authorization page is the one thing a user must visit here, so
        // make it a real button instead of dead text.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TextButton(onClick = { openUrl(AUTHORIZATION_URL) }) {
                Text("打开授权页面", style = MaterialTheme.typography.labelMedium)
            }
            Text(
                "或",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = {
                copyToClipboard(AUTHORIZATION_URL)
                copied = true
            }) {
                Text(
                    if (copied) "已复制" else "复制地址",
                    style = MaterialTheme.typography.labelMedium,
                    color = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            AUTHORIZATION_URL,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))

        // Proxy disclosure sits between the auth field and the login button.
        if (showProxy) {
            OutlinedTextField(
                value = proxyText,
                onValueChange = {
                    proxyText = it
                    onProxyChange(it)
                },
                label = { Text("代理地址") },
                placeholder = { Text("例如 http://127.0.0.1:17779") },
                singleLine = true,
                enabled = !connecting,
                isError = proxyText.isNotBlank() && proxySpec == null,
                supportingText = {
                    Text(
                        if (proxyText.isBlank()) {
                            "留空则直连"
                        } else if (proxySpec == null) {
                            "格式无法识别，示例：http://127.0.0.1:17779 或 socks5://127.0.0.1:1080"
                        } else {
                            "经 ${proxySpec.type.uppercase()} ${proxySpec.host}:${proxySpec.port} 连接"
                        },
                        style = MaterialTheme.typography.labelSmall,
                    )
                },
                modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
            )
            if (proxyText.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = bypassText,
                    onValueChange = {
                        bypassText = it
                        onBypassChange(it)
                    },
                    label = { Text("不走代理的地址") },
                    placeholder = { Text("例如 localhost, *.corp.local") },
                    singleLine = true,
                    enabled = !connecting,
                    supportingText = {
                        Text(
                            "留空即可。localhost 和 127.0.0.1 始终直连。",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                    modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(12.dp))
        } else {
            TextButton(onClick = { showProxy = true }) {
                Text("网络需要代理？", style = MaterialTheme.typography.labelMedium)
            }
            Spacer(Modifier.height(12.dp))
        }

        Button(
            onClick = { onConnect(auth) },
            enabled = !connecting && auth.isNotBlank(),
        ) {
            if (connecting) {
                CircularProgressIndicator(modifier = Modifier.height(16.dp), strokeWidth = 2.dp)
            } else {
                Text("登录")
            }
        }

    }
}
