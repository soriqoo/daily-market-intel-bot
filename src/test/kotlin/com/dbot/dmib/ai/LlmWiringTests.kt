package com.dbot.dmib.ai

import com.dbot.dmib.job.MarketReportService
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.util.ReflectionTestUtils

/** app.ai.* 설정에 따라 MarketReportService 에 어떤 LlmClient 가 주입되는지 확인한다. */
class LlmWiringTests {

    private fun MarketReportService.llm(): Any? = ReflectionTestUtils.getField(this, "llm")

    @Nested
    @SpringBootTest(properties = ["app.ai.enabled=true", "app.ai.provider=openai", "app.ai.openai.api-key=sk-test"])
    @ActiveProfiles("test")
    inner class OpenAiSelected {
        @Autowired
        lateinit var service: MarketReportService

        @Test
        fun `openai provider is injected`() = assertTrue(service.llm() is OpenAiClient)
    }

    @Nested
    @SpringBootTest(properties = ["app.ai.enabled=true", "app.ai.gemini.api-key=test-key"])
    @ActiveProfiles("test")
    inner class GeminiWithDefaultFallback {
        @Autowired
        lateinit var service: MarketReportService

        @Test
        fun `gemini is wrapped with the fallback model by default`() = assertTrue(service.llm() is FallbackLlmClient)
    }

    @Nested
    @SpringBootTest
    @ActiveProfiles("test")
    inner class Disabled {
        @Autowired
        lateinit var service: MarketReportService

        @Test
        fun `ai is off by default`() = assertNull(service.llm())
    }
}
