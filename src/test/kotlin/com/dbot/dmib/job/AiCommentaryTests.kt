package com.dbot.dmib.job

import com.dbot.dmib.domain.Metric
import com.dbot.dmib.domain.MetricKey
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

class AiCommentaryTests {

    private val om = jacksonObjectMapper()
    private val dec26 = LocalDate.of(2026, 12, 26)
    private val runDate = LocalDate.of(2026, 12, 28)

    // 2026-12-27/28 실제 브리프 수치
    private val metrics = listOf(
        Metric(MetricKey.SP500, dec26, BigDecimal("7378.44"), BigDecimal("7318.07")),
        Metric(MetricKey.NASDAQ, dec26, BigDecimal("25187.15"), BigDecimal("25028.96")),
        Metric(MetricKey.USDKRW, LocalDate.of(2026, 12, 29), BigDecimal("1335"), null),
        Metric(MetricKey.US10Y, dec26, BigDecimal("5.02"), BigDecimal("5.01"))
    )

    private fun output(summary: List<String>, risks: List<String> = listOf("변동성에 주의해야 합니다."), signal: String = "중립") =
        om.valueToTree<com.fasterxml.jackson.databind.JsonNode>(
            mapOf("signal" to signal, "summary" to summary, "risks" to risks, "actionItems" to listOf("현금 비중을 점검하세요."))
        )

    private fun review(json: com.fasterxml.jackson.databind.JsonNode) = reviewAiOutput(json, runDate, metrics)

    @Test
    fun `real 12-28 output with invented count is rejected`() {
        val json = output(
            summary = listOf(
                "뉴욕 증시 3대 지수가 완만한 상승세를 기록했습니다.",
                "미국 10년물 국채 금리가 연 5.02%로 높은 수준을 유지하고 있습니다.",
                "원달러 환율은 1,335원대에서 움직이고 있습니다."
            )
        )

        assertEquals(AiReview.Reject("원본에 없는 숫자 '3'"), review(json))
    }

    @Test
    fun `real 12-27 output with approximation is rejected`() {
        val json = output(
            summary = listOf(
                "미국 증시는 S&P 500(0.82%)과 나스닥(0.63%) 모두 소폭 상승 마감했습니다.",
                "미국 10년물 국채 금리는 5.02%로 높은 수준을 유지하고 있습니다.",
                "원달러 환율은 1,335원대에서 움직이고 있습니다."
            ),
            risks = listOf("국채 금리가 5%대에 머물러 있어 증시에 부담을 줄 수 있습니다.")
        )

        assertEquals(AiReview.Reject("원본에 없는 숫자 '5'"), review(json))
    }

    @Test
    fun `numbers copied from source passes including names, dates and separators`() {
        val json = output(
            summary = listOf(
                "12월 26일 종가 기준 S&P 500은 0.82%, 나스닥은 0.63% 올랐습니다.",
                "S&P 500 지수는 7,378.44pt, 전일 대비 60.37pt 상승했습니다.",
                "미국 10년물 금리는 5.02%로 전일 대비 +1bp 변했습니다. 환율은 1,335원입니다."
            )
        )

        assertTrue(review(json) is AiReview.Pass, review(json).toString())
    }

    @Test
    fun `answer without any number passes`() {
        assertTrue(review(output(summary = listOf("미국 증시가 소폭 상승했습니다."))) is AiReview.Pass)
    }

    @Test
    fun `malformed outputs are rejected`() {
        assertEquals(AiReview.Reject("JSON 형식이 아님"), review(om.createObjectNode().put("rawText", "그냥 문장")))
        assertEquals(AiReview.Reject("signal 값이 허용 범위 밖"), review(output(listOf("요약"), signal = "강세")))
        assertEquals(AiReview.Reject("summary 형식 오류"), review(output(emptyList())))
        assertEquals(AiReview.Reject("summary 형식 오류"), review(output(listOf("a", "b", "c", "d"))))
        assertEquals(AiReview.Reject("risks 형식 오류"), review(output(listOf("요약"), risks = listOf(" "))))
    }

    @Test
    fun `prompt carries the same number notation the gate allows`() {
        val prompt = buildAiPrompt(runDate, metrics)

        assertTrue(prompt.contains("- S&P 500 (관측일 2026-12-26): 값 7378.44, 전일 대비 60.37, 등락률 0.82%"), prompt)
        assertTrue(prompt.contains("- USDKRW (관측일 2026-12-29): 값 1335"), prompt)
        assertTrue(prompt.contains("- US 10Y (관측일 2026-12-26): 값 5.02, 변화 +1bp"), prompt)
    }

    @Test
    fun `prompt example carries no concrete number the model could copy`() {
        val rules = buildAiPrompt(runDate, metrics).substringAfter("규칙:")
        val stray = Regex("""\d""").findAll(rules).map { it.value }.toList()
        assertTrue(stray.isEmpty(), "rules contain digits: $stray")
    }

    @Test
    fun `signed number must keep the source sign`() {
        assertEquals(AiReview.Reject("원본에 없는 숫자 '-1'"), review(output(listOf("금리가 -1bp 내렸습니다."))))
        assertEquals(AiReview.Reject("원본에 없는 숫자 '−60.37'"), review(output(listOf("S&P 500이 −60.37pt 빠졌습니다."))))
        assertTrue(review(output(listOf("금리가 +1bp, S&P 500이 +60.37pt 올랐습니다."))) is AiReview.Pass)
    }

    @Test
    fun `yield percent change is not offered so it cannot be quoted`() {
        assertEquals(AiReview.Reject("원본에 없는 숫자 '0.20'"), review(output(listOf("국채 금리가 0.20% 상승했습니다."))))
    }

    @Test
    fun `iso date hyphens are not read as minus signs`() {
        assertTrue(review(output(listOf("2026-12-26 종가 기준입니다."))) is AiReview.Pass)
    }

    @Test
    fun `negative spread keeps its sign and the label numbers are allowed`() {
        val withSpread = metrics + Metric(MetricKey.US10Y2Y, dec26, BigDecimal("-0.12"), BigDecimal("-0.15"))
        val prompt = buildAiPrompt(runDate, withSpread)
        assertTrue(prompt.contains("- 10Y-2Y 금리차 (관측일 2026-12-26): 값 -0.12, 변화 +3bp"), prompt)

        fun reviewWith(text: String) = reviewAiOutput(output(listOf(text)), runDate, withSpread)
        assertTrue(reviewWith("10년물과 2년물 금리차가 -0.12%p로 역전이 3bp 줄었습니다.") is AiReview.Pass)
        assertEquals(AiReview.Reject("원본에 없는 숫자 '+0.12'"), reviewWith("금리차가 +0.12%p 입니다."))
        // 이름 속 '-2'(10Y-2Y)를 부호 있는 숫자로 허용하면 지어낸 변화가 통과한다
        assertEquals(AiReview.Reject("원본에 없는 숫자 '-2'"), reviewWith("금리차가 -2bp 줄었습니다."))
    }

    @Test
    fun `model text cannot inject slack mentions or links`() {
        val pass = AiReview.Pass("중립", listOf("<!channel> 확인 <https://evil.example|여기> & 끝"), listOf("r"), listOf("a"))
        val section = formatAiSection(pass)

        assertTrue(section.contains("• &lt;!channel&gt; 확인 &lt;https://evil.example|여기&gt; &amp; 끝"), section)
        assertTrue(!section.contains("<!channel>"))
    }
}
