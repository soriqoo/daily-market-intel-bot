package com.dbot.dmib.ai

import com.fasterxml.jackson.databind.JsonNode
import org.springframework.web.reactive.function.client.WebClient
import reactor.core.publisher.Mono

class OpenAiClient(
    private val webClient: WebClient,
    private val apiKey: String,
    private val model: String,
    private val baseUrl: String = "https://api.openai.com"
) : LlmClient {

    override fun generateJson(prompt: String): Mono<JsonNode> =
        webClient.postForModelJson(
            provider = "OpenAI",
            model = model,
            uri = "$baseUrl/v1/chat/completions",
            headers = { it.setBearerAuth(apiKey) },
            body = mapOf(
                "model" to model,
                // json_object 모드는 프롬프트에 'JSON' 이라는 단어가 있어야 한다(공통 프롬프트가 충족).
                "response_format" to mapOf("type" to "json_object"),
                "messages" to listOf(mapOf("role" to "user", "content" to prompt)),
                "temperature" to 0.2
            ),
            extractText = { root ->
                root["choices"]?.get(0)?.get("message")?.get("content")?.textValue()
            }
        )
}
