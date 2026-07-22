package de.tabmates.server.user.infra.botprotection

import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient

/**
 * Calls Cloudflare's siteverify endpoint with the site secret and the client-supplied token.
 * Builds its own [RestClient] via the static factory rather than injecting a `RestClient.Builder`
 * bean, which is not autoconfigured in this context. JSON responses ignore unknown fields (the
 * response also carries `challenge_ts`, `hostname`, `error-codes`, which we do not need).
 */
@Component
class CloudflareTurnstileClient(
    private val config: TurnstileConfig,
) : TurnstileClient {
    private val restClient = RestClient.builder().build()

    override fun isHuman(token: String): Boolean {
        val form =
            LinkedMultiValueMap<String, String>().apply {
                add("secret", config.secret)
                add("response", token)
            }

        val response =
            restClient
                .post()
                .uri(config.verifyUrl)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(TurnstileVerifyResponse::class.java)

        return response?.success == true
    }
}

data class TurnstileVerifyResponse(
    val success: Boolean = false,
)
