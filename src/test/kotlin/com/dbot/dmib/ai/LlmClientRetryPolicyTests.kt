package com.dbot.dmib.ai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.web.reactive.function.client.WebClientRequestException
import java.net.ConnectException
import java.net.URI

class LlmClientRetryPolicyTests {

    @Test
    fun serviceUnavailableIsRetryable() {
        assertTrue(LlmApiException("Gemini", 503, "service unavailable").isRetryableLlmError())
    }

    @Test
    fun resourceExhaustedStyleStatusIsRetryable() {
        assertTrue(LlmApiException("Gemini", 429, "quota exceeded").isRetryableLlmError())
    }

    @Test
    fun badRequestIsNotRetryable() {
        assertFalse(LlmApiException("Gemini", 400, "bad request").isRetryableLlmError())
    }

    @Test
    fun requestExceptionIsRetryable() {
        val error = WebClientRequestException(
            ConnectException("connection failed"),
            HttpMethod.POST,
            URI.create("https://generativelanguage.googleapis.com"),
            HttpHeaders.EMPTY
        )

        assertTrue(error.isRetryableLlmError())
    }

    @Test
    fun errorSnippetNormalizesNewlinesAndTruncates() {
        val snippet = "line1\nline2\r\nline3".toErrorSnippet(maxLength = 12)
        assertEquals("line1\\nline2", snippet)
    }
}
