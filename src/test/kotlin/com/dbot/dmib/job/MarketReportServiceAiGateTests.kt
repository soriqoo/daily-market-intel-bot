package com.dbot.dmib.job

import com.dbot.dmib.ai.LlmClient
import com.dbot.dmib.datasource.FredClient
import com.dbot.dmib.datasource.FxClient
import com.dbot.dmib.domain.Observation
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import reactor.core.publisher.Mono
import java.math.BigDecimal
import java.time.Duration
import java.time.LocalDate

/** 게이트 판정이 실제 Slack 본문에 어떻게 반영되는지 확인한다. */
class MarketReportServiceAiGateTests {

    private val om = jacksonObjectMapper()
    private val dec26 = LocalDate.of(2026, 12, 26)

    private fun obs(v: String, d: LocalDate = dec26) = Observation(d, BigDecimal(v))

    private val fred = mock(FredClient::class.java).also {
        `when`(it.fetchLatestAndPrev("SP500")).thenReturn(Mono.just(obs("7378.44") to obs("7318.07")))
        `when`(it.fetchLatestAndPrev("NASDAQCOM")).thenReturn(Mono.just(obs("25187.15") to obs("25028.96")))
        `when`(it.fetchLatestAndPrev("DGS10")).thenReturn(Mono.just(obs("5.02") to obs("5.01")))
        `when`(it.fetchLatestAndPrev("T10Y2Y")).thenReturn(Mono.just(obs("0.65") to obs("0.61")))
        `when`(it.fetchLatestAndPrev("VIXCLS")).thenReturn(Mono.just(obs("16.50") to obs("15.70")))
    }
    private val fx = mock(FxClient::class.java).also {
        `when`(it.fetchUsdKrw()).thenReturn(Mono.just(obs("1335", LocalDate.of(2026, 12, 29))))
    }

    private fun reportWith(reply: Mono<JsonNode>): MarketReportService.ReportResult {
        val llm = object : LlmClient {
            override fun generateJson(prompt: String) = reply
        }
        return MarketReportService(fx, fred, llm).buildReport(LocalDate.of(2026, 12, 28))
            .block(Duration.ofSeconds(5))!!
    }

    private fun slackWith(reply: Mono<JsonNode>): String = reportWith(reply).slackText

    private fun reply(summary: String): Mono<JsonNode> = Mono.just(
        om.valueToTree(
            mapOf("signal" to "중립", "summary" to listOf(summary), "risks" to listOf("변동성 주의"), "actionItems" to listOf("현금 비중 점검"))
        )
    )

    @Test
    fun `passing output is attached`() {
        val text = slackWith(reply("S&P 500이 0.82% 올랐습니다."))

        assertTrue(text.contains(":robot_face: *AI Analysis*"))
        // Slack 이스케이프로 & 는 &amp; 로 나간다(Slack 화면에서는 & 로 보임)
        assertTrue(text.contains("• S&amp;P 500이 0.82% 올랐습니다."))
    }

    @Test
    fun `dedup base text ignores ai wording so a same-day rerun is not resent`() {
        val first = reportWith(reply("S&P 500이 0.82% 올랐습니다."))
        val second = reportWith(reply("나스닥이 0.63% 올랐습니다."))

        assertTrue(first.slackText != second.slackText)
        assertEquals(first.baseText, second.baseText)
        assertFalse(first.baseText.contains("AI Analysis"))
    }

    @Test
    fun `rejected output is dropped and only the reason remains`() {
        val text = slackWith(reply("뉴욕 증시 3대 지수가 상승했습니다."))

        assertFalse(text.contains("3대 지수"))
        assertTrue(text.contains("• AI 해설 생략: 검증 실패 - 원본에 없는 숫자 '3'"))
        assertTrue(text.contains("• S&P 500: 7378.44 pt"), "rule-based brief must still be sent")
    }

    @Test
    fun `ai is skipped when any metric failed to load`() {
        `when`(fx.fetchUsdKrw()).thenReturn(Mono.error(IllegalStateException("boom")))

        val report = reportWith(reply("S&P 500이 0.82% 올랐습니다."))

        assertEquals(null, report.aiSection)
        assertTrue(report.slackText.contains("USDKRW fetch failed"))
    }

    @Test
    fun `ai still runs when only an auxiliary metric failed`() {
        `when`(fred.fetchLatestAndPrev("VIXCLS")).thenReturn(Mono.error(IllegalStateException("boom")))

        val report = reportWith(reply("S&P 500이 0.82% 올랐습니다."))

        assertTrue(report.aiSection!!.contains("S&amp;P 500이 0.82% 올랐습니다."))
        assertTrue(report.slackText.contains("VIX fetch failed"))
    }

    @Test
    fun `call failure keeps the rule-based brief`() {
        val text = slackWith(Mono.error(IllegalStateException("Retries exhausted: 3/3")))

        assertTrue(text.contains("• AI 해설 생략: 호출 실패 - Retries exhausted: 3/3"))
        assertTrue(text.contains("• S&P 500: 7378.44 pt"))
    }
}
