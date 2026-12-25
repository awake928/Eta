package io.github.mangi.eta.agent.auth

import io.github.mangi.eta.R
import io.github.mangi.eta.core.AppStrings
import io.github.mangi.eta.data.model.ProviderAuthModes
import kotlinx.serialization.Serializable

/** Kimi Code 订阅的 OAuth 客户端与本地账号标识；令牌接口不返回 id_token，账号主体由客户端标识。 */
internal object ProviderAuthConstants {
    const val KIMI_CLIENT_ID = "17e5f671-d194-4dfb-9706-5516cb48c098"
    const val KIMI_SUBJECT = "kimi-code"
}

internal data class ProviderAccountSummary(
    val email: String?,
    val displayName: String?,
    val needsReauthentication: Boolean,
    val planEnabled: Boolean,
)

internal data class ProviderCredentialBinding(
    val providerId: String,
    val authMode: String,
    val generation: Long,
)

internal class ProviderLoginPrompt(
    val authorizationUrl: String,
    val userCode: String? = null,
) {
    override fun toString(): String = "ProviderLoginPrompt(redacted)"
}

internal class ProviderAuthException(val code: String, message: String) : RuntimeException(message)

@Serializable
internal data class ProviderCredential(
    val authMode: String,
    val clientId: String,
    val subject: String? = null,
    val email: String? = null,
    val displayName: String? = null,
    val accessToken: String = "",
    val refreshToken: String = "",
    val idToken: String = "",
    val accountId: String? = null,
    val expiresAt: Long = 0,
    val scopes: Set<String> = emptySet(),
) {
    val planEnabled: Boolean
        get() = when (authMode) {
            ProviderAuthModes.OPENAI_CHATGPT -> clientId == CodexOAuth.CLIENT_ID && !accountId.isNullOrBlank()
            ProviderAuthModes.XAI_GROK -> "grok-cli:access" in scopes
            ProviderAuthModes.KIMI_CODE -> clientId == ProviderAuthConstants.KIMI_CLIENT_ID
            else -> false
        }

    fun summary() = ProviderAccountSummary(email, displayName, subject == null || accessToken.isBlank() ||
        (authMode == ProviderAuthModes.OPENAI_CHATGPT && !planEnabled), planEnabled)

    fun withoutTokens() = copy(accessToken = "", refreshToken = "", idToken = "", accountId = null, expiresAt = 0)

    override fun toString(): String = "ProviderCredential(redacted)"
}

internal enum class OAuthProvider(
    val authMode: String,
    val issuer: String,
    val tokenEndpoint: String,
    val revocationEndpoint: String?,
    val signingAlgorithm: String,
) {
    OPENAI(
        ProviderAuthModes.OPENAI_CHATGPT,
        "https://auth.openai.com",
        "https://auth.openai.com/oauth/token",
        null,
        "RS256",
    ),
    XAI(
        ProviderAuthModes.XAI_GROK,
        "https://auth.x.ai",
        "https://auth.x.ai/oauth2/token",
        "https://auth.x.ai/oauth2/revoke",
        "ES256",
    ),
    KIMI(
        ProviderAuthModes.KIMI_CODE,
        "https://auth.kimi.com",
        "https://auth.kimi.com/api/oauth/token",
        null,
        "RS256",
    );

    val jwksUrl: String get() = "$issuer/.well-known/jwks.json"

    companion object {
        fun fromAuthMode(mode: String): OAuthProvider = entries.firstOrNull { it.authMode == mode }
            ?: throw ProviderAuthException(
                "unsupported_auth_mode",
                AppStrings.get(R.string.auth_err_unsupported_auth_mode, "当前连接不支持账号登录"),
            )
    }
}
