package dev.aigw.app.ui.providers.opencodezen

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.aigw.app.ui.SectionCard
import dev.aigw.app.ui.SectionLabel
import dev.aigw.app.ui.providers.ProviderUi
import dev.aigw.app.ui.providers.ProviderUiActions
import dev.aigw.core.pool.AccountStatus
import dev.aigw.core.provider.opencodezen.OpenCodeZenProvider

/**
 * OpenCode Zen：只支持粘贴自己的 API Key（没有浏览器登录可走）。
 *
 * 刻意不提供「免费模型公共凭据」这类入口：那需要冒充 OpenCode 客户端才拿得到，
 * 属于绕过 Zen 的使用限制，不属于本项目的做法。
 */
object OpenCodeZenUi : ProviderUi {

    override val id = OpenCodeZenProvider.ID

    override fun description() = "自己的 Zen API Key（聊天 / Claude / GPT 多协议）"

    @Composable
    override fun Icon(modifier: Modifier) {
        Icon(
            imageVector = Icons.Filled.Code,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = modifier,
        )
    }

    @Composable
    override fun LoginEntry(accounts: List<AccountStatus>, actions: ProviderUiActions) {
        var raw by remember { mutableStateOf("") }

        SectionCard(enterIndex = 0) {
            SectionLabel("添加账号")
            Text(
                text = "在 opencode.ai/auth 生成 API Key 后粘贴到这里。一个 Key 一个账号，多个 Key 就是多个账号，按余额自动选号。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = raw,
                onValueChange = { raw = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("API Key") },
                singleLine = true,
            )
            Button(
                onClick = {
                    val trimmed = raw.trim()
                    if (trimmed.isNotEmpty()) {
                        actions.onImport(id, trimmed)
                        raw = ""
                    }
                },
                enabled = raw.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("添加账号")
            }
            Text(
                text = "模型按 Zen 目录自动分流：聊天模型走 chat-completions，Claude 走 messages，GPT 走 responses；" +
                    "Gemini 只有 Google 原生协议，网关暂不支持。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
