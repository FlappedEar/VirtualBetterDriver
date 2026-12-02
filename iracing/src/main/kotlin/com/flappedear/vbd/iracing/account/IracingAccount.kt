package com.flappedear.vbd.iracing.account

import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.util.Base64

/**
 * The driver's iRacing account for iRacing's data API (FBBD-523): the OAuth client iRacing issued
 * ([clientId]) and the driver's login ([username]). The client secret and the password are kept only
 * masked, as iRacing's token endpoint takes them ([mask]): never as typed, never in a log.
 *
 * iRacing's data API takes an OAuth access token; a desktop tool gets one with the
 * "password_limited" grant, which needs a client id and secret that iRacing registers for the
 * driver (oauth.iracing.com, "Client Registration"; paused for new clients when checked on
 * 2 Dec 2026).
 */
data class IracingAccount(
    val clientId: String,
    val maskedSecret: String,
    val username: String,
    val maskedPassword: String,
) {
    init {
        require(clientId.isNotBlank() && username.isNotBlank()) { "an account needs a client id and a login" }
        require(maskedSecret.isNotEmpty() && maskedPassword.isNotEmpty()) { "an account needs its secret and password" }
    }

    /** Never the masked values: they log in as well as the typed ones. */
    override fun toString() = "IracingAccount(clientId=$clientId, username=$username)"

    companion object {
        /** An account from what the driver typed; the secret and the password are masked at once. */
        fun of(clientId: String, clientSecret: String, username: String, password: String) = IracingAccount(
            clientId.trim(), mask(clientSecret, clientId), username.trim(), mask(password, username),
        )

        /**
         * iRacing's masking of a secret: base64(SHA-256(secret + lower(trim(id)))), where id is the
         * client id for the client secret and the login for the password.
         */
        fun mask(secret: String, id: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest((secret + id.trim().lowercase()).toByteArray())
            return Base64.getEncoder().encodeToString(digest)
        }
    }
}

/** What iRacing's token endpoint answered. */
sealed interface TokenAnswer {
    /** A token for the data API, good for [expiresInSeconds]. */
    data class Token(val accessToken: String, val expiresInSeconds: Long?) : TokenAnswer {
        override fun toString() = "Token(expiresInSeconds=$expiresInSeconds)"
    }

    /** Refused or failed: iRacing's error code and text, or the HTTP status. */
    data class Refused(val status: Int, val error: String?, val description: String?) : TokenAnswer
}

/** iRacing's OAuth token endpoint (oauth.iracing.com), the "password_limited" grant only. */
object IracingTokens {
    const val Endpoint = "https://oauth.iracing.com/oauth2/token"

    /** The form body of a token request for [account]: percent-encoded, as the endpoint wants. */
    fun requestBody(account: IracingAccount): String = listOf(
        "grant_type" to "password_limited",
        "client_id" to account.clientId,
        "client_secret" to account.maskedSecret,
        "username" to account.username,
        "password" to account.maskedPassword,
        "scope" to "iracing.auth",
    ).joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, Charsets.UTF_8) }

    /** The answer in [body], a JSON object, with HTTP [status]. */
    fun answer(status: Int, body: String): TokenAnswer {
        val token = field(body, "access_token")
        if (status == HttpOk && token != null) return TokenAnswer.Token(token, number(body, "expires_in"))
        return TokenAnswer.Refused(status, field(body, "error"), field(body, "error_description"))
    }

    /** Asks the endpoint for a token; slow (iRacing says two seconds or more). */
    fun request(account: IracingAccount, client: HttpClient = HttpClient.newHttpClient()): TokenAnswer {
        val request = HttpRequest.newBuilder(URI.create(Endpoint))
            .timeout(Duration.ofSeconds(TimeoutSeconds))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(requestBody(account)))
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        return answer(response.statusCode(), response.body())
    }

    private fun field(json: String, name: String): String? =
        Regex("\"" + Regex.escape(name) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(json)?.groupValues?.get(1)

    private fun number(json: String, name: String): Long? =
        Regex("\"" + Regex.escape(name) + "\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toLongOrNull()

    private const val HttpOk = 200
    private const val TimeoutSeconds = 30L
}
