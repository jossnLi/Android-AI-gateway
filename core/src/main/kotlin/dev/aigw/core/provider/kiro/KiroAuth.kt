package dev.aigw.core.provider.kiro

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.aigw.core.provider.CreditInfo
import dev.aigw.core.provider.CreditUnit
import dev.aigw.core.provider.ProviderAccount
import dev.aigw.core.provider.QuotaPack
import dev.aigw.core.util.HttpSupport
import dev.aigw.core.util.arrayOrNull
import dev.aigw.core.util.asObjectOrNull
import dev.aigw.core.util.boolOrNull
import dev.aigw.core.util.firstString
import dev.aigw.core.util.longOrNull
import dev.aigw.core.util.objOrNull
import dev.aigw.core.util.stringOrNull
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToLong

/**
 * Kiro（`kiro.dev`）的认证、Token 刷新、凭证导入与额度查询辅助。
 *
 * 参考 `magpie-community/plugins/packages/kiro/index.mjs` 实现：
 * - 支持 AWS Builder ID（PKCE + OIDC `/client/register` + `/authorize` + `/token`）浏览器登录；
 * - 支持粘贴 `ksk_...` API Key 或 `kiro-auth-token.json`（Google / Github / BuilderId / Enterprise）导入；
 * - 支持 `social`（`prod.{region}.auth.desktop.kiro.dev/refreshToken`）与 `idc`（`oidc.{region}.amazonaws.com/token`）刷新。
 */
internal object KiroAuth {

    const val DEFAULT_REGION = "us-east-1"
    const val CALLBACK_PORT = 3128
    const val CALLBACK_PATH = "/oauth/callback"
    const val BUILDER_ID_START_URL = "https://view.awsapps.com/start"
    const val BUILDER_ID_PROFILE_ARN = "arn:aws:codewhisperer:us-east-1:638616132270:profile/AAAACCCCXXXX"
    const val DESKTOP_USER_AGENT = "Kiro-Desktop/0.2.13 (darwin; arm64)"

    val CREDIT_REGIONS = listOf("us-east-1", "eu-central-1")
    private val AWS_REGION_REGEX = Regex("^[a-z]{2}(?:-[a-z]+)+-\\d{1,2}$")
    private val PROFILE_ARN_REGEX = Regex("^arn:aws:codewhisperer:[a-z]{2}(?:-[a-z]+)+-\\d{1,2}:\\d{12}:profile/[A-Za-z0-9_-]+$")
    private val SCOPES = listOf(
        "codewhisperer:completions",
        "codewhisperer:analysis",
        "codewhisperer:conversations",
        "codewhisperer:transformations",
        "codewhisperer:taskassist",
    )

    private val BONUS_GONE = setOf("EXPIRED", "REVOKED", "CANCELLED", "CANCELED")

    fun runtimeBase(region: String): String = "https://runtime.${validRegion(region)}.kiro.dev"
    fun managementBase(region: String): String = "https://management.${validRegion(region)}.kiro.dev"
    fun oidcBase(region: String): String = "https://oidc.${validRegion(region)}.amazonaws.com"
    fun refreshUrl(region: String): String = "https://prod.${validRegion(region)}.auth.desktop.kiro.dev/refreshToken"

    fun validRegion(region: String): String {
        val trimmed = region.trim().ifEmpty { DEFAULT_REGION }
        return if (AWS_REGION_REGEX.matches(trimmed)) trimmed else DEFAULT_REGION
    }

    fun apiRegionOf(profileArn: String, authRegion: String): String {
        val parts = profileArn.split(":")
        if (parts.size > 4 && parts[3] in CREDIT_REGIONS) return parts[3]
        return if (authRegion.startsWith("eu-")) "eu-central-1" else DEFAULT_REGION
    }

    fun isValidProfileArn(arn: String): Boolean = PROFILE_ARN_REGEX.matches(arn.trim())

    data class KiroCredential(
        val accessToken: String,
        val refreshToken: String = "",
        val expiresAtMillis: Long = 0L,
        val method: String = METHOD_IDC,
        val loginProvider: String = "BuilderId",
        val region: String = DEFAULT_REGION,
        val profileArn: String = "",
        val clientId: String = "",
        val clientSecret: String = "",
        val builderId: Boolean = false,
        val email: String = "",
    ) {
        val isApiKey: Boolean get() = method == METHOD_API_KEY

        fun tokenTypeHeader(): String = when (method) {
            METHOD_API_KEY -> "API_KEY"
            METHOD_IDC -> "SSO_OIDC"
            else -> ""
        }

        fun isFresh(skewSeconds: Long, nowMillis: Long): Boolean {
            if (isApiKey || expiresAtMillis <= 0L) return accessToken.isNotBlank()
            return accessToken.isNotBlank() && expiresAtMillis - nowMillis > skewSeconds * 1000L
        }

        fun toSecretJson(): String = JsonObject().apply {
            addProperty("accessToken", accessToken)
            if (refreshToken.isNotBlank()) addProperty("refreshToken", refreshToken)
            if (expiresAtMillis > 0L) addProperty("expiresAtMillis", expiresAtMillis)
            addProperty("method", method)
            if (loginProvider.isNotBlank()) addProperty("loginProvider", loginProvider)
            addProperty("region", validRegion(region))
            if (profileArn.isNotBlank()) addProperty("profileArn", profileArn)
            if (clientId.isNotBlank()) addProperty("clientId", clientId)
            if (clientSecret.isNotBlank()) addProperty("clientSecret", clientSecret)
            if (builderId) addProperty("builderId", true)
            if (email.isNotBlank()) addProperty("email", email)
        }.toString()

        companion object {
            const val METHOD_SOCIAL = "social"
            const val METHOD_IDC = "idc"
            const val METHOD_API_KEY = "apikey"
        }
    }

    data class PendingOAuth(
        val state: String,
        val verifier: String,
        val clientId: String,
        val clientSecret: String,
        val region: String,
        val redirectUri: String,
    )

    fun parseCredential(account: ProviderAccount): KiroCredential? {
        val raw = account.secret.trim()
        if (raw.isEmpty()) return null
        if (raw.startsWith("ksk_")) {
            return KiroCredential(
                accessToken = raw,
                method = KiroCredential.METHOD_API_KEY,
                loginProvider = "ApiKey",
                region = DEFAULT_REGION,
            )
        }
        val obj = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull() ?: return null
        val access = obj.firstString("accessToken", "access_token", "access").orEmpty()
        val refresh = obj.firstString("refreshToken", "refresh_token", "refresh").orEmpty()
        if (access.isBlank() && refresh.isBlank()) return null
        val method = obj.firstString("method").orEmpty().ifEmpty {
            if (obj.firstString("clientId", "client_id").orEmpty().isNotBlank()) {
                KiroCredential.METHOD_IDC
            } else {
                KiroCredential.METHOD_SOCIAL
            }
        }
        val loginProvider = obj.firstString("loginProvider", "provider").orEmpty()
        val builderId = obj.boolOrNull("builderId") == true ||
            loginProvider.equals("BuilderId", ignoreCase = true)
        val region = validRegion(obj.firstString("region", "idcRegion").orEmpty())
        val expiresAtMillis = obj.longOrNull("expiresAtMillis")
            ?: parseExpiresAt(obj.get("expiresAt") ?: obj.get("expires_at"))
        return KiroCredential(
            accessToken = access,
            refreshToken = refresh,
            expiresAtMillis = expiresAtMillis,
            method = method,
            loginProvider = loginProvider,
            region = region,
            profileArn = obj.firstString("profileArn", "profile_arn").orEmpty(),
            clientId = obj.firstString("clientId", "client_id").orEmpty(),
            clientSecret = obj.firstString("clientSecret", "client_secret").orEmpty(),
            builderId = builderId,
            email = obj.firstString("email").orEmpty(),
        )
    }

    fun startBuilderIdOAuth(region: String = DEFAULT_REGION): Pair<String, PendingOAuth> {
        val targetRegion = validRegion(region)
        val regBody = JsonObject().apply {
            addProperty("clientName", "Kiro IDE")
            addProperty("clientType", "public")
            add("scopes", com.google.gson.JsonArray().apply { SCOPES.forEach { add(it) } })
            add("grantTypes", com.google.gson.JsonArray().apply {
                add("authorization_code")
                add("refresh_token")
            })
            add("redirectUris", com.google.gson.JsonArray().apply {
                add("http://127.0.0.1/oauth/callback")
            })
            addProperty("issuerUrl", BUILDER_ID_START_URL)
        }
        val regResp = postJson("${oidcBase(targetRegion)}/client/register", regBody.toString())
        val clientId = regResp.stringOrNull("clientId")
            ?: throw IllegalStateException("AWS OIDC 未返回 clientId")
        val clientSecret = regResp.stringOrNull("clientSecret").orEmpty()
        val state = randomUrlSafe(24)
        val verifier = randomUrlSafe(48)
        val challenge = sha256UrlSafe(verifier)
        val redirectUri = "http://127.0.0.1:$CALLBACK_PORT$CALLBACK_PATH"
        val query = listOf(
            "response_type" to "code",
            "client_id" to clientId,
            "redirect_uri" to redirectUri,
            "scopes" to SCOPES.joinToString(","),
            "state" to state,
            "code_challenge" to challenge,
            "code_challenge_method" to "S256",
        ).joinToString("&") { (k, v) -> "$k=${urlEncode(v)}" }
        val url = "${oidcBase(targetRegion)}/authorize?$query"
        return url to PendingOAuth(state, verifier, clientId, clientSecret, targetRegion, redirectUri)
    }

    fun exchangeBuilderIdCode(pending: PendingOAuth, code: String, nowMillis: Long): KiroCredential {
        val body = JsonObject().apply {
            addProperty("clientId", pending.clientId)
            addProperty("clientSecret", pending.clientSecret)
            addProperty("grantType", "authorization_code")
            addProperty("redirectUri", pending.redirectUri)
            addProperty("code", code)
            addProperty("codeVerifier", pending.verifier)
        }
        val resp = postJson("${oidcBase(pending.region)}/token", body.toString())
        val access = resp.stringOrNull("accessToken")
            ?: throw IllegalStateException("AWS OIDC 未返回 accessToken")
        val refresh = resp.stringOrNull("refreshToken").orEmpty()
        val expiresIn = resp.longOrNull("expiresIn") ?: 3600L
        return KiroCredential(
            accessToken = access,
            refreshToken = refresh,
            expiresAtMillis = nowMillis + expiresIn.coerceAtLeast(60L) * 1000L,
            method = KiroCredential.METHOD_IDC,
            loginProvider = "BuilderId",
            region = pending.region,
            profileArn = BUILDER_ID_PROFILE_ARN,
            clientId = pending.clientId,
            clientSecret = pending.clientSecret,
            builderId = true,
        )
    }

    fun refreshCredential(credential: KiroCredential, nowMillis: Long): KiroCredential {
        if (credential.isApiKey) return credential
        if (credential.refreshToken.isBlank()) {
            throw IllegalStateException("Kiro 凭证缺少 refreshToken，无法刷新")
        }
        return when (credential.method) {
            KiroCredential.METHOD_SOCIAL -> {
                val body = JsonObject().apply { addProperty("refreshToken", credential.refreshToken) }
                val resp = postJson(
                    url = refreshUrl(credential.region),
                    body = body.toString(),
                    extraHeaders = mapOf("User-Agent" to DESKTOP_USER_AGENT),
                )
                val access = resp.stringOrNull("accessToken")
                    ?: throw IllegalStateException("Kiro 刷新未返回 accessToken")
                val expiresIn = resp.longOrNull("expiresIn") ?: 3600L
                val profileArn = resp.stringOrNull("profileArn").orEmpty().ifEmpty { credential.profileArn }
                credential.copy(
                    accessToken = access,
                    refreshToken = resp.stringOrNull("refreshToken").orEmpty().ifEmpty { credential.refreshToken },
                    expiresAtMillis = nowMillis + expiresIn.coerceAtLeast(60L) * 1000L,
                    profileArn = profileArn,
                )
            }
            KiroCredential.METHOD_IDC -> {
                if (credential.clientId.isBlank() || credential.clientSecret.isBlank()) {
                    throw IllegalStateException("AWS Builder ID / IAM Identity Center 刷新缺少 clientId 或 clientSecret")
                }
                val body = JsonObject().apply {
                    addProperty("clientId", credential.clientId)
                    addProperty("clientSecret", credential.clientSecret)
                    addProperty("refreshToken", credential.refreshToken)
                    addProperty("grantType", "refresh_token")
                }
                val resp = postJson("${oidcBase(credential.region)}/token", body.toString())
                val access = resp.stringOrNull("accessToken")
                    ?: throw IllegalStateException("AWS OIDC 刷新未返回 accessToken")
                val expiresIn = resp.longOrNull("expiresIn") ?: 3600L
                credential.copy(
                    accessToken = access,
                    refreshToken = resp.stringOrNull("refreshToken").orEmpty().ifEmpty { credential.refreshToken },
                    expiresAtMillis = nowMillis + expiresIn.coerceAtLeast(60L) * 1000L,
                )
            }
            else -> throw IllegalStateException("不支持的 Kiro 登录方式：${credential.method}")
        }
    }

    fun resolveProfileArn(credential: KiroCredential): KiroCredential {
        if (credential.isApiKey) {
            for (region in CREDIT_REGIONS) {
                val resp = runCatching {
                    controlCall(
                        region = region,
                        credential = credential,
                        target = "AmazonCodeWhispererService.GetProfile",
                        body = "{}",
                    )
                }.getOrNull()
                val arn = resp?.objOrNull("profile")?.stringOrNull("arn").orEmpty()
                if (arn.isNotBlank()) return credential.copy(profileArn = arn, region = region)
            }
            return credential
        }
        if (isValidProfileArn(credential.profileArn)) return credential
        if (credential.builderId) return credential.copy(profileArn = BUILDER_ID_PROFILE_ARN)
        for (region in CREDIT_REGIONS) {
            val resp = runCatching {
                managementCall(region, credential, "List-Available-Profiles", emptyMap(), "{}")
            }.getOrNull()
            val profiles = resp?.arrayOrNull("profiles") ?: continue
            for (item in profiles) {
                val arn = item.asObjectOrNull()?.stringOrNull("arn").orEmpty()
                if (arn.isNotBlank()) return credential.copy(profileArn = arn)
            }
        }
        return credential.copy(profileArn = BUILDER_ID_PROFILE_ARN, builderId = true)
    }

    fun fetchUsageLimits(credential: KiroCredential): JsonObject {
        val resolved = resolveProfileArn(credential)
        if (resolved.isApiKey) {
            return controlCall(
                region = resolved.region,
                credential = resolved,
                target = "AmazonCodeWhispererService.GetUsageLimits",
                body = """{"origin":"KIRO_CLI"}""",
                query = mapOf("origin" to "KIRO_CLI"),
            )
        }
        val apiRegion = apiRegionOf(resolved.profileArn, resolved.region)
        val query = linkedMapOf(
            "origin" to "KIRO_CLI",
            "profileArn" to resolved.profileArn,
            "resourceType" to "CREDIT",
            "isEmailRequired" to "true",
        )
        return managementCall(apiRegion, resolved, "Get-Usage-Limits", query, null)
    }

    fun summarizeCredits(usageJson: JsonObject, nowMillis: Long): Pair<CreditInfo, List<QuotaPack>> {
        val packs = mutableListOf<QuotaPack>()
        var mainRemain = 0L
        var mainLimit = 0L
        val breakdownList = usageJson.arrayOrNull("usageBreakdownList") ?: com.google.gson.JsonArray()
        for (el in breakdownList) {
            val item = el.asObjectOrNull() ?: continue
            val trial = item.objOrNull("freeTrialInfo")
            if (trial != null && trial.stringOrNull("freeTrialStatus")?.uppercase(Locale.US) == "ACTIVE") {
                val limit = (trial.doubleOrNull("usageLimitWithPrecision") ?: 0.0).roundToLong()
                val used = (trial.doubleOrNull("currentUsageWithPrecision") ?: 0.0).roundToLong()
                if (limit > 0) {
                    val remain = (limit - used).coerceAtLeast(0L)
                    packs += QuotaPack(
                        name = "Free Trial",
                        limit = limit,
                        used = used,
                        remain = remain,
                        expireAt = trial.longOrNull("freeTrialExpiry") ?: 0L,
                    )
                }
            }
            val bonuses = item.arrayOrNull("bonuses") ?: com.google.gson.JsonArray()
            for (bEl in bonuses) {
                val b = bEl.asObjectOrNull() ?: continue
                val status = b.stringOrNull("status")?.uppercase(Locale.US).orEmpty()
                if (status in BONUS_GONE) continue
                val limit = (b.doubleOrNull("usageLimit") ?: 0.0).roundToLong()
                val used = (b.doubleOrNull("currentUsage") ?: 0.0).roundToLong()
                val expires = b.longOrNull("expiresAt") ?: 0L
                if (limit <= 0 || (expires > 0 && expires * 1000L <= nowMillis)) continue
                packs += QuotaPack(
                    name = b.stringOrNull("displayName") ?: "Bonus credits",
                    limit = limit,
                    used = used,
                    remain = (limit - used).coerceAtLeast(0L),
                    expireAt = expires,
                )
            }
            val used = (item.doubleOrNull("currentUsageWithPrecision") ?: 0.0).roundToLong()
            val limit = (item.doubleOrNull("usageLimitWithPrecision") ?: 0.0).roundToLong()
            val reset = item.longOrNull("nextDateReset") ?: usageJson.longOrNull("nextDateReset") ?: 0L
            val name = item.firstString("displayNamePlural", "displayName") ?: "Credits"
            if (limit > 0) {
                val remain = (limit - used).coerceAtLeast(0L)
                packs += QuotaPack(
                    name = name,
                    limit = limit,
                    used = used,
                    remain = remain,
                    expireAt = reset,
                )
                mainRemain += remain
                mainLimit += limit
            }
        }
        val activeTrial = packs.firstOrNull { it.name == "Free Trial" && it.remain > 0 }
        val effectiveRemain = if (mainLimit > 0) mainRemain else activeTrial?.remain ?: 0L
        val effectiveLimit = if (mainLimit > 0) mainLimit else activeTrial?.limit ?: 0L
        val percent = if (effectiveLimit > 0) {
            ((effectiveRemain * 100.0) / effectiveLimit).roundToLong().coerceIn(0L, 100L)
        } else {
            0L
        }
        return CreditInfo(
            balance = percent,
            known = true,
            unit = CreditUnit.PERCENT,
        ) to packs
    }

    fun importAccount(raw: String, nowMillis: Long): ProviderAccount? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("ksk_")) {
            val baseCred = KiroCredential(
                accessToken = trimmed,
                method = KiroCredential.METHOD_API_KEY,
                loginProvider = "ApiKey",
                region = DEFAULT_REGION,
            )
            val resolved = resolveProfileArn(baseCred)
            val hash = sha256Hex(trimmed).take(8)
            return ProviderAccount(
                providerId = KiroProvider.ID,
                uid = "apikey:$hash",
                nickname = "Kiro Key ($hash)",
                secret = resolved.toSecretJson(),
            )
        }
        val parsed = runCatching { JsonParser.parseString(trimmed) }.getOrNull() ?: return null
        val firstObj = extractCredentialObject(parsed) ?: return null
        val access = firstObj.firstString("accessToken", "access_token", "access").orEmpty()
        val refresh = firstObj.firstString("refreshToken", "refresh_token", "refresh").orEmpty()
        if (access.isBlank() && refresh.isBlank()) return null

        val rawProvider = firstObj.firstString("provider", "loginProvider", "idp", "loginMethod").orEmpty()
        val authMethod = firstObj.firstString("authMethod", "auth_method", "auth", "method").orEmpty()
        val clientId = firstObj.firstString("clientId", "client_id").orEmpty()
        val clientSecret = firstObj.firstString("clientSecret", "client_secret").orEmpty()
        val startUrl = firstObj.firstString("startUrl", "start_url", "issuerUrl").orEmpty()
        val isAws = authMethod.equals("idc", true) || authMethod.equals("builderid", true) ||
            rawProvider.equals("BuilderId", true) || rawProvider.equals("Enterprise", true) ||
            clientId.isNotBlank() || startUrl.isNotBlank()
        val method = if (isAws) KiroCredential.METHOD_IDC else KiroCredential.METHOD_SOCIAL
        val loginProvider = when {
            rawProvider.equals("google", true) -> "Google"
            rawProvider.equals("github", true) -> "Github"
            rawProvider.equals("builderid", true) || startUrl == BUILDER_ID_START_URL -> "BuilderId"
            rawProvider.equals("enterprise", true) || startUrl.isNotBlank() -> "Enterprise"
            isAws -> "BuilderId"
            else -> "Google"
        }
        val builderId = loginProvider == "BuilderId"
        val region = if (method == KiroCredential.METHOD_SOCIAL) {
            DEFAULT_REGION
        } else {
            validRegion(firstObj.firstString("region", "idcRegion", "idc_region", "authRegion").orEmpty())
        }
        var cred = KiroCredential(
            accessToken = access,
            refreshToken = refresh,
            expiresAtMillis = parseExpiresAt(firstObj.get("expiresAt") ?: firstObj.get("expires_at")),
            method = method,
            loginProvider = loginProvider,
            region = region,
            profileArn = firstObj.firstString("profileArn", "profile_arn").orEmpty(),
            clientId = clientId,
            clientSecret = clientSecret,
            builderId = builderId,
            email = firstObj.firstString("email", "accountId").orEmpty(),
        )
        if (!cred.isFresh(120L, nowMillis) && cred.refreshToken.isNotBlank()) {
            cred = refreshCredential(cred, nowMillis)
        }
        cred = resolveProfileArn(cred)
        val usage = runCatching { fetchUsageLimits(cred) }.getOrNull()
        val email = usage?.objOrNull("userInfo")?.stringOrNull("email").orEmpty().ifEmpty { cred.email }
        cred = cred.copy(email = email)
        val uidSeed = (email.ifEmpty { sha256Hex(refresh.ifEmpty { access }).take(8) }) + ":" + loginProvider.lowercase(Locale.US)
        val nickname = if (email.isNotBlank()) "$email ($loginProvider)" else "Kiro ($loginProvider)"
        return ProviderAccount(
            providerId = KiroProvider.ID,
            uid = uidSeed,
            nickname = nickname,
            secret = cred.toSecretJson(),
        )
    }

    private fun extractCredentialObject(el: JsonElement): JsonObject? {
        if (el.isJsonArray) {
            for (item in el.asJsonArray) {
                extractCredentialObject(item)?.let { return it }
            }
            return null
        }
        if (!el.isJsonObject) return null
        val obj = el.asJsonObject
        val nestedCreds = obj.objOrNull("credentials")
        if (nestedCreds != null) {
            val merged = obj.deepCopy()
            for ((k, v) in nestedCreds.entrySet()) merged.add(k, v)
            return merged
        }
        val accounts = obj.arrayOrNull("accounts")
        if (accounts != null) {
            for (item in accounts) {
                extractCredentialObject(item)?.let { return it }
            }
        }
        if (obj.firstString("refreshToken", "refresh_token", "accessToken", "access_token") != null) {
            return obj
        }
        return null
    }

    fun managementCall(
        region: String,
        credential: KiroCredential,
        method: String,
        query: Map<String, String>,
        body: String?,
    ): JsonObject {
        val qs = if (body == null && query.isNotEmpty()) {
            "?" + query.entries.joinToString("&") { (k, v) -> "${urlEncode(k)}=${urlEncode(v)}" }
        } else {
            ""
        }
        val url = "${managementBase(region)}/$method$qs"
        val headers = linkedMapOf(
            "Authorization" to "Bearer ${credential.accessToken}",
            "Accept" to "application/json",
        )
        val tokenType = credential.tokenTypeHeader()
        if (tokenType.isNotEmpty()) headers["tokentype"] = tokenType
        if (body != null) headers["Content-Type"] = "application/json"
        val conn = HttpSupport.open(
            url = url,
            method = if (body != null) "POST" else "GET",
            headers = headers,
            body = body,
            connectTimeoutMs = 15_000,
            readTimeoutMs = 20_000,
        )
        try {
            val status = conn.responseCode
            val text = HttpSupport.readBody(conn)
            if (status !in 200..299) {
                throw KiroHttpException(status, text)
            }
            return JsonParser.parseString(text).asJsonObject
        } finally {
            conn.disconnect()
        }
    }

    fun controlCall(
        region: String,
        credential: KiroCredential,
        target: String,
        body: String,
        query: Map<String, String> = emptyMap(),
    ): JsonObject {
        val qs = if (query.isNotEmpty()) {
            "?" + query.entries.joinToString("&") { (k, v) -> "${urlEncode(k)}=${urlEncode(v)}" }
        } else {
            ""
        }
        val url = "${managementBase(region)}/$qs"
        val headers = linkedMapOf(
            "Authorization" to "Bearer ${credential.accessToken}",
            "Content-Type" to "application/x-amz-json-1.0",
            "X-Amz-Target" to target,
            "x-amzn-codewhisperer-optout" to "false",
        )
        val tokenType = credential.tokenTypeHeader()
        if (tokenType.isNotEmpty()) headers["tokentype"] = tokenType
        val conn = HttpSupport.open(
            url = url,
            method = "POST",
            headers = headers,
            body = body,
            connectTimeoutMs = 15_000,
            readTimeoutMs = 20_000,
        )
        try {
            val status = conn.responseCode
            val text = HttpSupport.readBody(conn)
            if (status !in 200..299) {
                throw KiroHttpException(status, text)
            }
            return JsonParser.parseString(text).asJsonObject
        } finally {
            conn.disconnect()
        }
    }

    private fun postJson(
        url: String,
        body: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): JsonObject {
        val headers = linkedMapOf(
            "Content-Type" to "application/json",
            "Accept" to "application/json",
        )
        headers.putAll(extraHeaders)
        val conn: HttpURLConnection = HttpSupport.open(
            url = url,
            method = "POST",
            headers = headers,
            body = body,
            connectTimeoutMs = 15_000,
            readTimeoutMs = 30_000,
        )
        try {
            val status = conn.responseCode
            val text = HttpSupport.readBody(conn)
            if (status !in 200..299) {
                throw KiroHttpException(status, text)
            }
            return JsonParser.parseString(text).asJsonObject
        } finally {
            conn.disconnect()
        }
    }

    private fun parseExpiresAt(el: JsonElement?): Long {
        if (el == null || el.isJsonNull) return 0L
        if (el.isJsonPrimitive && el.asJsonPrimitive.isNumber) {
            val n = el.asLong
            return if (n < 100_000_000_000L) n * 1000L else n
        }
        val text = el.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
        if (text.isEmpty()) return 0L
        return runCatching { Instant.parse(text).toEpochMilli() }
            .getOrElse { runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrDefault(0L) }
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private fun randomUrlSafe(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun sha256UrlSafe(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(StandardCharsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun JsonObject.doubleOrNull(name: String): Double? =
        get(name)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asDouble }.getOrNull() }
}

internal class KiroHttpException(val status: Int, val body: String) :
    RuntimeException("Kiro HTTP $status: ${body.take(240)}")
