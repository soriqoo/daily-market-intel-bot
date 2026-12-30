package com.dbot.dmib.job

import com.dbot.dmib.domain.Metric
import com.dbot.dmib.domain.MetricType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

class BriefFormatTests {

    private val dec26 = LocalDate.of(2026, 12, 26)

    private fun y10(prev: String, value: String) =
        Metric(US10Y, MetricType.YIELD, dec26, BigDecimal(value), BigDecimal(prev))

    // 2026-12-27(일) 실제 브리프 수치: 미국 12/26 종가가 이틀 연속 그대로 나갔던 사례
    private val weekendMetrics = listOf(
        Metric(SP500, MetricType.INDEX, dec26, BigDecimal("7378.44"), BigDecimal("7318.07")),
        Metric(NASDAQ, MetricType.INDEX, dec26, BigDecimal("25187.15"), BigDecimal("25028.96")),
        Metric(USDKRW, MetricType.FX, LocalDate.of(2026, 12, 29), BigDecimal("1335"), null),
        y10(prev = "5.01", value = "5.02")
    )

    @Test
    fun `brief shows observation dates instead of presenting old data as today`() {
        val text = formatSlack(LocalDate.of(2026, 12, 28), weekendMetrics, emptyList())

        assertTrue(text.contains("12/26 종가 · S&P ▲ 0.82% | Nasdaq ▲ 0.63% | 환율 1335원 | 10Y 5.02%"), text)
        assertTrue(text.contains("• S&P 500: 7378.44 pt (Δ 60.37 / 0.82%) · 12/26"), text)
        assertTrue(text.contains("• USDKRW: 1335 원/달러 · 12/29 갱신"), text)
        assertTrue(text.contains("• US 10Y: 5.02 % (Δ +1bp) · 12/26"), text)
    }

    @Test
    fun `quiet day produces no repeated level-based sentences`() {
        val (sp, nq, fx, y) = weekendMetrics

        assertEquals(emptyList<String>(), buildInterpretations(sp, nq, fx, y))
        assertEquals(emptyList<String>(), buildActions(sp, nq, fx, y))
    }

    @Test
    fun `yield jump and band crossing are reported once`() {
        val jump = y10(prev = "4.90", value = "5.02")

        assertEquals(
            listOf(
                "미국 10년물 금리가 하루 새 +12bp 올라 성장주 밸류에이션 부담이 커질 수 있습니다.",
                "미국 10년물 금리가 5%대로 올라섰습니다."
            ),
            buildInterpretations(null, null, null, jump)
        )
        assertEquals(listOf("금리 민감 자산(성장주·장기채·리츠) 비중을 점검합니다."), buildActions(null, null, null, jump))
    }

    @Test
    fun `yield drop of exactly 10bp counts and small drop across band only reports crossing`() {
        assertEquals(
            listOf("미국 10년물 금리가 하루 새 -10bp 내려 성장주에 우호적인 흐름입니다."),
            buildInterpretations(null, null, null, y10(prev = "4.55", value = "4.45"))
        )
        assertEquals(
            listOf("미국 10년물 금리가 4%대로 내려왔습니다."),
            buildInterpretations(null, null, null, y10(prev = "5.01", value = "4.98"))
        )
    }
}
