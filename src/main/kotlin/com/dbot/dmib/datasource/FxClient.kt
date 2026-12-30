package com.dbot.dmib.datasource

import com.dbot.dmib.domain.Observation
import com.fasterxml.jackson.databind.JsonNode
import org.springframework.http.HttpHeaders
import org.springframework.web.reactive.function.client.WebClient
import reactor.core.publisher.Mono
import java.time.Instant
import java.time.ZoneId

class FxClient(
    private val webClient: WebClient,
    private val zone: ZoneId = ZoneId.of("Asia/Seoul")
) {

    /** USD/KRW 최신값과 소스 갱신일. */
    fun fetchUsdKrw(): Mono<Observation> {
        return webClient.get()
            .uri("https://open.er-api.com/v6/latest/USD")
            .header(HttpHeaders.ACCEPT, "application/json")
            .header(HttpHeaders.USER_AGENT, "dmib-bot/1.0")
            .retrieve()
            .bodyToMono(JsonNode::class.java)
            .map { node -> parseUsdKrw(node) }
    }

    internal fun parseUsdKrw(node: JsonNode): Observation {
        // 이 API는 rates가 node["rates"] 아래에 있고, 갱신 시각은 time_last_update_unix(초)다.
        val krw = node["rates"]?.get("KRW")
        val updatedAt = node["time_last_update_unix"]?.takeIf { it.canConvertToLong() }?.asLong()

        if (krw == null || updatedAt == null) {
            val snippet = node.toString().take(300)
            error("FX response missing rates.KRW or time_last_update_unix, body=$snippet")
        }

        return Observation(
            date = Instant.ofEpochSecond(updatedAt).atZone(zone).toLocalDate(),
            value = krw.asText().toBigDecimal()
        )
    }
}
