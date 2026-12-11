package dev.aigw.app.ui.providers.kiro

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.aigw.app.R
import dev.aigw.app.ui.QuotaPackBar
import dev.aigw.app.ui.SectionCard
import dev.aigw.app.ui.SectionLabel
import dev.aigw.app.ui.providers.ProviderUi
import dev.aigw.app.ui.providers.ProviderUiActions
import dev.aigw.core.pool.AccountStatus
import dev.aigw.core.provider.kiro.KiroProvider

object KiroUi : ProviderUi {

    override val id = KiroProvider.ID

    override fun description() = "AWS Builder ID / Kiro 凭证（Claude / Auto）"

    override val iconOpticalScale: Float get() = 0.88f

    @Composable
    override fun Icon(modifier: Modifier) {
        Image(
            painter = painterResource(R.drawable.provider_kiro),
            contentDescription = null,
            modifier = modifier,
        )
    }

    @Composable
    override fun LoginEntry(accounts: List<AccountStatus>, actions: ProviderUiActions) {
        var expanded by remember { mutableStateOf(false) }
        var raw by remember { mutableStateOf("") }

        SectionCard(enterIndex = 0) {
            SectionLabel("登录")
            Button(
                onClick = { actions.onWebLogin(id, "") },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("在浏览器中登录 AWS Builder ID")
            }
            OutlinedButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (expanded) "收起凭证导入" else "导入 API Key（ksk_…）或凭证 JSON")
            }
            if (expanded) {
                Text(
                    text = "支持粘贴 Kiro API Key（ksk_…）或 kiro-auth-token.json（含 Google / GitHub / BuilderId / Enterprise 的 refreshToken）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = raw,
                    onValueChange = { raw = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("ksk_… 或 JSON 凭证") },
                    maxLines = 5,
                )
                Button(
                    onClick = {
                        val trimmed = raw.trim()
                        if (trimmed.isNotEmpty()) {
                            actions.onImport(id, trimmed)
                            raw = ""
                            expanded = false
                        }
                    },
                    enabled = raw.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("导入账号")
                }
            }
        }
    }

    @Composable
    override fun AccountExtra(status: AccountStatus, actions: ProviderUiActions) {
        val packs = actions.creditPacksOf(id, status.uid)
        LaunchedEffect(id, status.uid) {
            if (packs.isEmpty()) {
                actions.onLoadCreditPacks(id, status.uid)
            }
        }
        if (packs.isEmpty()) return

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (pack in packs) {
                QuotaPackBar(pack)
            }
        }
    }
}
