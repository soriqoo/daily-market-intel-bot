package com.dbot.dmib.job

import com.dbot.dmib.domain.Metric
import com.dbot.dmib.domain.MetricKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

class BriefFormatTests {

    private val dec26 = LocalDate.of(2026, 12, 26)

    private fun y10(prev: String, value: String) =
        Metric(MetricKey.US10Y, dec26, BigDecimal(value), BigDecimal(prev))

    // 2026-12-27(일) 실제 브리프 수치: 미국 12/26 종가가 이틀 연속 그대로 나갔던 사례
    private val weekendMetrics = listOf(
        Metric(MetricKey.SP500, dec26, BigDecimal("7378.44"), BigDecimal("7318.07")),
        Metric(MetricKey.NASDAQ, dec26, BigDecimal("25187.15"), BigDecimal("25028.96")),
        Metric(MetricKey.USDKRW, LocalDate.of(2026, 12, 29), BigDecimal("1335"), null),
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

    private fun vix(prev: String, value: String) = Metric(MetricKey.VIX, dec26, BigDecimal(value), BigDecimal(prev))
    private fun spread(prev: String, value: String) = Metric(MetricKey.US10Y2Y, dec26, BigDecimal(value), BigDecimal(prev))

    @Test
    fun `vix and spread lines show change with their own units`() {
        val text = formatSlack(
            LocalDate.of(2026, 12, 28),
            weekendMetrics + vix(prev = "15.70", value = "16.50") + spread(prev = "0.62", value = "0.65"),
            emptyList()
        )

        assertTrue(text.contains("• VIX: 16.50 (Δ 0.80 / 5.10%) · 12/26"), text)
        assertTrue(text.contains("• 10Y-2Y 금리차: 0.65 %p (Δ +3bp) · 12/26"), text)
        assertTrue(text.contains("• 특이 신호 없음"), text)
    }

    @Test
    fun `vix spike and level crossing are reported with an action`() {
        val jump = vix(prev = "18.00", value = "21.60")

        assertEquals(
            listOf("변동성 지수(VIX)가 하루 새 20.00% 뛰어 시장 불안이 커졌습니다.", "VIX 가 20을 넘어 불안 구간에 들어섰습니다."),
            buildInterpretations(null, null, null, null, vix = jump)
        )
        assertEquals(
            listOf("변동성이 커진 구간이라 신규 매수는 한 번에 하지 말고 나눠서 할지 점검합니다."),
            buildActions(null, null, null, null, vix = jump)
        )
    }

    @Test
    fun `vix falling below 30 leaves the fear zone without a buy action`() {
        val calm = vix(prev = "31.00", value = "29.00")

        assertEquals(listOf("VIX 가 30 아래로 내려와 공포 구간을 벗어났습니다."), buildInterpretations(null, null, null, null, vix = calm))
        assertEquals(
            listOf("변동성 지수(VIX)가 하루 새 20.00% 떨어져 시장 불안이 누그러졌습니다."),
            buildInterpretations(null, null, null, null, vix = vix(prev = "25.00", value = "20.00"))
        )
        assertEquals(emptyList<String>(), buildActions(null, null, null, null, vix = calm))
    }

    @Test
    fun `spread sign change reports inversion start and end only`() {
        assertEquals(
            listOf("장단기 금리차(10Y-2Y)가 마이너스로 돌아섰습니다(역전). 경기 둔화 신호로 흔히 해석합니다."),
            buildInterpretations(null, null, null, null, spread = spread(prev = "0.02", value = "-0.03"))
        )
        assertEquals(
            listOf("장단기 금리차(10Y-2Y) 역전이 풀렸습니다."),
            buildInterpretations(null, null, null, null, spread = spread(prev = "-0.01", value = "0.00"))
        )
        // 전일 0.00 → 0.03: 0 으로 나누기 없이 계산된다
        val fromZero = spread(prev = "0.00", value = "0.03")
        assertEquals(null, fromZero.changePct)
        assertEquals("+3", fromZero.bpText())
        assertEquals(emptyList<String>(), buildInterpretations(null, null, null, null, spread = spread(prev = "-0.20", value = "-0.25")))
    }
}
