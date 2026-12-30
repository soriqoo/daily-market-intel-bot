package com.dbot.dmib.ai

import com.dbot.dmib.config.AppProperties
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.web.reactive.function.client.WebClient
import java.net.InetSocketAddress
import java.time.Duration

/** 공급자별 요청 형식과 응답 파싱을 로컬 HTTP 서버로 확인한다. */
class LlmClientRequestTests {

    private data class Captured(val path: String, val query: String?, val headers: Map<String, String>, val body: String)

    private val om = jacksonObjectMapper()
    private val webClient = WebClient.create()
    private lateinit var server: HttpServer
    private val captured = mutableListOf<Captured>()
    private var responseStatus = 200
    private var responseBody = ""

    private val baseUrl get() = "http://localhost:${server.address.port}"

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        server.createContext("/") { ex ->
            captured += Captured(
                path = ex.requestURI.path,
                query = ex.requestURI.query,
                headers = ex.requestHeaders.mapKeys { it.key.lowercase() }.mapValues { it.value.first() },
                body = ex.requestBody.readBytes().decodeToString()
            )
            val bytes = responseBody.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(responseStatus, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @AfterEach
    fun stop() = server.stop(0)

    private fun geminiReply(text: String) =
        om.writeValueAsString(mapOf("candidates" to listOf(mapOf("content" to mapOf("parts" to listOf(mapOf("text" to text)))))))

    @Test
    fun `gemini sends api key in header not in url and parses fenced json`() {
        responseBody = geminiReply("```json\n{\"signal\":\"중립\"}\n```")

        val result = GeminiClient(webClient, "secret-key", "gemini-test", baseUrl)
            .generateJson("prompt").block(Duration.ofSeconds(5))!!

        assertEquals("중립", result["signal"].asText())
        val req = captured.single()
        assertEquals("/v1beta/models/gemini-test:generateContent", req.path)
        assertNull(req.query)
        assertEquals("secret-key", req.headers["x-goog-api-key"])
        assertEquals("prompt", om.readTree(req.body)["contents"][0]["parts"][0]["text"].asText())
        assertEquals("application/json", om.readTree(req.body)["generationConfig"]["responseMimeType"].asText())
    }

    @Test
    fun `openai sends request body with bearer auth and parses message content`() {
        responseBody = om.writeValueAsString(
            mapOf("choices" to listOf(mapOf("message" to mapOf("content" to "{\"signal\":\"부정\"}"))))
        )

        val result = OpenAiClient(webClient, "sk-test", "gpt-test", baseUrl)
            .generateJson("prompt").block(Duration.ofSeconds(5))!!

        assertEquals("부정", result["signal"].asText())
        val req = captured.single()
        assertEquals("/v1/chat/completions", req.path)
        assertEquals("Bearer sk-test", req.headers["authorization"])
        val body = om.readTree(req.body)
        assertEquals("gpt-test", body["model"].asText())
        assertEquals("json_object", body["response_format"]["type"].asText())
        assertEquals("prompt", body["messages"][0]["content"].asText())
    }

    @Test
    fun `non json model output is wrapped as rawText`() {
        responseBody = geminiReply("그냥 문장입니다")

        val result = GeminiClient(webClient, "k", "m", baseUrl).generateJson("p").block(Duration.ofSeconds(5))!!

        assertEquals("그냥 문장입니다", result["rawText"].asText())
    }

    @Test
    fun `json array or empty output is wrapped as rawText not treated as analysis`() {
        assertEquals("[1,2]", parseModelJson("[1,2]")["rawText"].asText())
        assertEquals("", parseModelJson("  ")["rawText"].asText())
    }

    @Test
    fun `null message content is a failure not an empty analysis`() {
        responseBody = "{\"choices\":[{\"message\":{\"content\":null,\"refusal\":\"no\"}}]}"

        assertThrows<IllegalStateException> {
            OpenAiClient(webClient, "k", "m", baseUrl).generateJson("p").block(Duration.ofSeconds(5))
        }
    }

    @Test
    fun `api error message never carries the provider response body`() {
        assertEquals("OpenAI status=401", LlmApiException("OpenAI", 401, "Incorrect API key sk-****").message)
    }

    @Test
    fun `client error is surfaced without retry`() {
        responseStatus = 400
        responseBody = "{\"error\":\"bad\"}"

        val error = assertThrows<LlmApiException> {
            GeminiClient(webClient, "k", "m", baseUrl).generateJson("p").block(Duration.ofSeconds(5))
        }

        assertEquals(400, error.statusCode)
        assertEquals(1, captured.size)
    }

    @Test
    fun `provider selection picks client or disables ai on bad config`() {
        val key = AppProperties.Ai.Provider(apiKey = "k", model = "m")
        fun ai(provider: String, gemini: AppProperties.Ai.Provider = AppProperties.Ai.Provider(), openai: AppProperties.Ai.Provider = AppProperties.Ai.Provider(), enabled: Boolean = true) =
            createLlmClient(webClient, AppProperties.Ai(enabled = enabled, provider = provider, gemini = gemini, openai = openai))

        assertTrue(ai("gemini", gemini = key) is GeminiClient)
        assertTrue(ai("openai", openai = key) is OpenAiClient)
        assertNull(ai("gemini", gemini = key, enabled = false))
        assertNull(ai("claude", gemini = key))
        assertNull(ai("gemini"))
        assertNull(ai("openai", gemini = key))
    }
}
