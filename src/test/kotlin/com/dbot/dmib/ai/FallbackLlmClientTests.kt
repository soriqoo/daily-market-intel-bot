package com.dbot.dmib.ai

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import reactor.core.publisher.Mono
import reactor.util.retry.Retry
import java.time.Duration

class FallbackLlmClientTests {

    private val ok: JsonNode = jacksonObjectMapper().createObjectNode().put("signal", "중립")

    private class Counting(private val reply: () -> Mono<JsonNode>) : LlmClient {
        var calls = 0
        override fun generateJson(prompt: String): Mono<JsonNode> = Mono.defer { calls++; reply() }
    }

    /** postForModelJson 처럼 재시도를 다 쓴 뒤의 오류(RetryExhaustedException)를 흉내 낸다. */
    private fun exhausted(status: Int): Mono<JsonNode> =
        Mono.error<JsonNode>(LlmApiException("Gemini", status, "")).retryWhen(Retry.max(1))

    private fun run(primaryReply: () -> Mono<JsonNode>): Pair<Result<JsonNode?>, Counting> {
        val fallback = Counting { Mono.just(ok) }
        val client = FallbackLlmClient(Counting(primaryReply), fallback, "lite")
        return runCatching { client.generateJson("p").block(Duration.ofSeconds(5)) } to fallback
    }

    @Test
    fun `overloaded primary falls back once`() {
        val (result, fallback) = run { exhausted(503) }
        assertEquals(ok, result.getOrThrow())
        assertEquals(1, fallback.calls)
    }

    @Test
    fun `client errors do not fall back`() {
        val (result, fallback) = run { Mono.error(LlmApiException("Gemini", 400, "")) }
        assertThrows(LlmApiException::class.java) { result.getOrThrow() }
        assertEquals(0, fallback.calls)
    }

    @Test
    fun `healthy primary never touches fallback`() {
        val (result, fallback) = run { Mono.just(ok) }
        assertEquals(ok, result.getOrThrow())
        assertEquals(0, fallback.calls)
    }
}
