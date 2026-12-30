package com.dbot.dmib.ai

import com.fasterxml.jackson.databind.JsonNode
import org.springframework.web.reactive.function.client.WebClient
import reactor.core.publisher.Mono

class GeminiClient(
    private val webClient: WebClient,
    private val apiKey: String,
    private val model: String,
    private val baseUrl: String = "https://generativelanguage.googleapis.com"
) : LlmClient {

    // API 키는 URL 쿼리가 아니라 헤더로 보낸다. URL 은 예외 메시지·로그에 남기 쉽다.
    override fun generateJson(prompt: String): Mono<JsonNode> =
        webClient.postForModelJson(
            provider = "Gemini",
            model = model,
            uri = "$baseUrl/v1beta/models/$model:generateContent",
            headers = { it.set("x-goog-api-key", apiKey) },
            body = mapOf(
                "contents" to listOf(
                    mapOf(
                        "role" to "user",
                        "parts" to listOf(mapOf("text" to prompt))
                    )
                ),
                "generationConfig" to mapOf(
                    "temperature" to 0.2,
                    // 코드펜스·설명 문장 없이 JSON 만 내도록 강제한다(형식 검증은 AiCommentary 게이트가 한 번 더 한다).
                    "responseMimeType" to "application/json"
                )
            ),
            extractText = { root ->
                root["candidates"]?.get(0)?.get("content")?.get("parts")?.get(0)?.get("text")?.textValue()
            }
        )
}
