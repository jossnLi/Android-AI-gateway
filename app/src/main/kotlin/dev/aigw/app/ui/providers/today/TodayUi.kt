package dev.aigw.app.ui.providers.today

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.aigw.app.R
import dev.aigw.app.ui.ChoiceChip
import dev.aigw.app.ui.QuotaPackBar
import dev.aigw.app.ui.SectionCard
import dev.aigw.app.ui.SectionLabel
import dev.aigw.app.ui.providers.ProviderUi
import dev.aigw.app.ui.providers.ProviderUiActions
import dev.aigw.core.pool.AccountStatus
import dev.aigw.core.provider.today.TodayConstants
import dev.aigw.core.provider.today.TodayProvider
import kotlinx.coroutines.delay

object TodayUi : ProviderUi {

    override val id = TodayProvider.ID

    private const val RESEND_SECONDS = 60

    override fun description() = "Today AI 双端（国内站 todayai.cn / 国际站 today.ai）"

    override val iconOpticalScale: Float get() = 0.92f

    @Composable
    override fun Icon(modifier: Modifier) {
        Image(
            painter = painterResource(R.drawable.provider_today),
            contentDescription = null,
            modifier = modifier,
        )
    }

    @Composable
    override fun LoginEntry(accounts: List<AccountStatus>, actions: ProviderUiActions) {
        val savedRegion = actions.providerOptionOf(id, "region", TodayConstants.REGION_CN)
        var region by remember(savedRegion) { mutableStateOf(savedRegion) }
        var ccode by rememberSaveable { mutableStateOf("86") }
        var target by remember { mutableStateOf("") }
        var code by remember { mutableStateOf("") }
        var countdown by remember { mutableStateOf(0) }
        var showImport by remember { mutableStateOf(false) }
        var rawImport by remember { mutableStateOf("") }

        LaunchedEffect(countdown) {
            if (countdown > 0) {
                delay(1_000)
                countdown -= 1
            }
        }

        val isGlobal = region == TodayConstants.REGION_GLOBAL

        SectionCard(enterIndex = 0) {
            SectionLabel("站点与登录")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ChoiceChip(
                    text = "国内站 (todayai.cn)",
                    selected = !isGlobal,
                    onClick = {
                        region = TodayConstants.REGION_CN
                        actions.onUpdateProviderOption(id, "region", TodayConstants.REGION_CN)
                    },
                )
                ChoiceChip(
                    text = "国际站 (today.ai)",
                    selected = isGlobal,
                    onClick = {
                        region = TodayConstants.REGION_GLOBAL
                        actions.onUpdateProviderOption(id, "region", TodayConstants.REGION_GLOBAL)
                    },
                )
            }

            if (isGlobal) {
                OutlinedTextField(
                    value = target,
                    onValueChange = { target = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                    label = { Text("邮箱地址") },
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = ccode,
                        onValueChange = { value -> ccode = value.filter(Char::isDigit).take(4) },
                        modifier = Modifier.width(88.dp),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        label = { Text("国家码") },
                    )
                    OutlinedTextField(
                        value = target,
                        onValueChange = { target = it.filter(Char::isDigit).take(15) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                        label = { Text("手机号") },
                    )
                }
            }

            OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                label = { Text(if (isGlobal) "6 位邮箱验证码" else "6 位短信验证码") },
            )

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val sendCcode = if (isGlobal) "email" else ccode.trim()
                OutlinedButton(
                    onClick = {
                        countdown = RESEND_SECONDS
                        actions.onSmsLogin(id, target.trim(), "", sendCcode) { error ->
                            if (error.isNotEmpty()) countdown = 0
                        }
                    },
                    enabled = target.isNotBlank() && countdown == 0,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (countdown > 0) "${countdown} 秒后重发" else "发送验证码")
                }
                Button(
                    onClick = {
                        actions.onSmsLogin(id, target.trim(), code.trim(), sendCcode) { error ->
                            if (error.isEmpty()) code = ""
                        }
                    },
                    enabled = target.isNotBlank() && code.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("登录")
                }
            }

            OutlinedButton(
                onClick = { showImport = !showImport },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (showImport) "收起 Cookie / Token 导入" else "导入 Cookie 或 Bearer Token")
            }

            if (showImport) {
                Text(
                    text = "支持粘贴 better-auth.session_token=…（可自动续期）、Bearer JWT 或 JSON 凭证；" +
                        "纯 Cookie/Token 将按当前选择的「${if (isGlobal) "国际站" else "国内站"}」验证。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = rawImport,
                    onValueChange = { rawImport = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Cookie / Bearer Token / JSON") },
                    maxLines = 4,
                )
                Button(
                    onClick = {
                        val trimmed = rawImport.trim()
                        if (trimmed.isNotEmpty()) {
                            val payload = if (trimmed.startsWith("{") ||
                                trimmed.startsWith("cn:", ignoreCase = true) ||
                                trimmed.startsWith("global:", ignoreCase = true)
                            ) {
                                trimmed
                            } else {
                                "$region:$trimmed"
                            }
                            actions.onImport(id, payload)
                            rawImport = ""
                            showImport = false
                        }
                    },
                    enabled = rawImport.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("导入账号")
                }
            }
        }
    }

    @Composable
    override fun AccountExtra(status: AccountStatus, actions: ProviderUiActions) {
        val region = actions.regionOf(id, status.uid)
        val regionLabel = when (region) {
            TodayConstants.REGION_GLOBAL -> "国际站 (today.ai)"
            TodayConstants.REGION_CN -> "国内站 (todayai.cn)"
            else -> ""
        }
        val packs = actions.creditPacksOf(id, status.uid)
        LaunchedEffect(id, status.uid) {
            if (packs.isEmpty()) {
                actions.onLoadCreditPacks(id, status.uid)
            }
        }
        if (regionLabel.isEmpty() && packs.isEmpty()) return

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (regionLabel.isNotEmpty()) {
                Text(
                    text = "站点：$regionLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            for (pack in packs) {
                QuotaPackBar(pack)
            }
        }
    }
}
