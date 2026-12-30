package com.dbot.dmib.job

import com.dbot.dmib.domain.Metric
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/*
 * 규칙 기반 브리프 본문(숫자·해석·행동 항목). 외부 호출 없는 순수 함수만 둔다.
 *
 * 해석 원칙: 매일 같은 문장이 반복되지 않도록 "수준"이 아니라 "변화"에 반응한다.
 * - 지수: 하루 등락 ±1% 이상
 * - 10년물: 하루 변화 ±10bp 이상, 또는 1%p 구간을 넘나든 날(예: 4%대 → 5%대)
 * - 환율: 직전 값이 없어 수준 기준을 유지한다.
 */

internal const val SP500 = "S&P 500"
internal const val NASDAQ = "Nasdaq"
internal const val USDKRW = "USDKRW"
internal const val US10Y = "US 10Y"

private val INDEX_MOVE = BigDecimal("1.00")
private val YIELD_MOVE_BP = BigDecimal("10")
private val FX_HIGH = BigDecimal("1400")
private val FX_LOW = BigDecimal("1300")
private val MMDD = DateTimeFormatter.ofPattern("MM/dd")

internal fun LocalDate.mmdd(): String = format(MMDD)

/** 10년물 하루 변화(bp). 금리 단위가 %라서 1%p = 100bp. */
internal fun Metric.changeBp(): BigDecimal? = change?.multiply(BigDecimal(100))?.setScale(0, RoundingMode.HALF_UP)

private fun signed(v: BigDecimal): String = if (v.signum() > 0) "+${v.toPlainString()}" else v.toPlainString()

private fun directionSymbol(pct: BigDecimal): String =
    when {
        pct.signum() > 0 -> "▲"
        pct.signum() < 0 -> "▼"
        else -> "="
    }

/**
 * Slack 메시지를 한국 개인 투자자가 빠르게 훑어볼 수 있는 형태로 정리한다.
 * 각 숫자에는 소스 관측일을 붙여, 주말·휴장일에 지난 데이터가 오늘 것처럼 보이지 않게 한다.
 */
internal fun formatSlack(runDate: LocalDate, metrics: List<Metric>, errors: List<String>): String {
    val sp = metrics.find { it.name == SP500 }
    val nq = metrics.find { it.name == NASDAQ }
    val fx = metrics.find { it.name == USDKRW }
    val y10 = metrics.find { it.name == US10Y }

    fun pct(m: Metric?): String =
        m?.changePct?.setScale(2, RoundingMode.HALF_UP)?.toPlainString()?.let { "$it%" } ?: "-"

    fun delta(m: Metric?): String =
        m?.change?.setScale(2, RoundingMode.HALF_UP)?.toPlainString() ?: "-"

    fun num0(v: BigDecimal): String = v.setScale(0, RoundingMode.HALF_UP).toPlainString()
    fun num2(v: BigDecimal): String = v.setScale(2, RoundingMode.HALF_UP).toPlainString()

    val usCloseDate = (sp ?: nq)?.asOf
    val headlineParts = buildList {
        sp?.changePct?.let { add("S&P ${directionSymbol(it)} ${pct(sp)}") }
        nq?.changePct?.let { add("Nasdaq ${directionSymbol(it)} ${pct(nq)}") }
        fx?.let { add("환율 ${num0(it.value)}원") }
        y10?.let { add("10Y ${num2(it.value)}%") }
    }
    val headline = if (headlineParts.isEmpty()) {
        "데이터 수집 중"
    } else {
        usCloseDate?.let { "${it.mmdd()} 종가 · " }.orEmpty() + headlineParts.joinToString(" | ")
    }

    fun indexLine(label: String, m: Metric?): String =
        m?.let { "• $label: ${num2(it.value)} pt (Δ ${delta(it)} / ${pct(it)}) · ${it.asOf.mmdd()}" } ?: "• $label: N/A"

    val metricLines = buildList {
        add(indexLine("S&P 500", sp))
        add(indexLine("Nasdaq", nq))
        add(fx?.let { "• USDKRW: ${num0(it.value)} 원/달러 · ${it.asOf.mmdd()} 갱신" } ?: "• USDKRW: N/A")
        add(
            y10?.let { m ->
                val bp = m.changeBp()?.let { " (Δ ${signed(it)}bp)" }.orEmpty()
                "• US 10Y: ${num2(m.value)} %$bp · ${m.asOf.mmdd()}"
            } ?: "• US 10Y: N/A"
        )
    }

    val interpretationLines = buildInterpretations(sp, nq, fx, y10)
        .ifEmpty { listOf("특이 신호 없음") }
        .map { "• $it" }

    val actionLines = buildActions(sp, nq, fx, y10)
        .ifEmpty { listOf("추가 점검 항목 없음") }
        .map { "• $it" }

    val errorLines = if (errors.isEmpty()) listOf("• none") else errors.map { "• $it" }

    return buildList {
        add(":bar_chart: *DMIB Morning Brief* ($runDate)")
        add("")
        add("*Headline*")
        add(headline)
        add("")
        add(":pushpin: *Metrics*")
        addAll(metricLines)
        add("")
        add(":compass: *Interpretation*")
        addAll(interpretationLines)
        add("")
        add(":dart: *Action Items*")
        addAll(actionLines)
        add("")
        add(if (errors.isEmpty()) ":white_check_mark: *Fetch Errors*" else ":warning: *Fetch Errors*")
        addAll(errorLines)
    }.joinToString("\n")
}

internal fun buildInterpretations(sp: Metric?, nq: Metric?, fx: Metric?, y10: Metric?): List<String> {
    val out = mutableListOf<String>()

    sp?.changePct?.let { p ->
        if (p <= INDEX_MOVE.negate()) out.add("미국 대형주 지수가 약세라면 오늘 장 초반 변동성 확대에 대비하는 편이 좋습니다.")
        if (p >= INDEX_MOVE) out.add("미국 대형주 지수가 강세여서 위험자산 선호 분위기가 이어질 수 있습니다.")
    }

    nq?.changePct?.let { p ->
        if (p <= INDEX_MOVE.negate()) out.add("나스닥 약세가 크면 성장주와 고밸류 종목의 변동성을 더 주의해서 볼 필요가 있습니다.")
        if (p >= INDEX_MOVE) out.add("나스닥 강세는 기술주 심리 개선 신호로 해석할 수 있습니다.")
    }

    y10?.let { m ->
        val bp = m.changeBp()
        if (bp != null && bp >= YIELD_MOVE_BP) {
            out.add("미국 10년물 금리가 하루 새 ${signed(bp)}bp 올라 성장주 밸류에이션 부담이 커질 수 있습니다.")
        }
        if (bp != null && bp <= YIELD_MOVE_BP.negate()) {
            out.add("미국 10년물 금리가 하루 새 ${signed(bp)}bp 내려 성장주에 우호적인 흐름입니다.")
        }

        val prevBand = m.prevValue?.setScale(0, RoundingMode.FLOOR)
        val band = m.value.setScale(0, RoundingMode.FLOOR)
        if (prevBand != null && band != prevBand) {
            val dir = if (band > prevBand) "올라섰습니다" else "내려왔습니다"
            out.add("미국 10년물 금리가 ${band.toPlainString()}%대로 $dir.")
        }
    }

    // ponytail: 환율은 직전 값이 없어 수준 기준이라 해당 구간에선 매일 반복된다. 전일 값을 저장하면 변화 기준으로 바꾼다.
    fx?.value?.let { v ->
        if (v >= FX_HIGH) out.add("원달러 환율이 1400원 이상이면 환차손과 변동성 관리가 더 중요해집니다.")
        if (v <= FX_LOW) out.add("원달러 환율이 1300원 아래면 환 부담이 완화된 구간으로 볼 수 있습니다.")
    }

    return out.distinct().take(4)
}

internal fun buildActions(sp: Metric?, nq: Metric?, fx: Metric?, y10: Metric?): List<String> {
    val out = mutableListOf<String>()

    val bigMove = listOfNotNull(sp?.changePct?.abs(), nq?.changePct?.abs()).any { it >= INDEX_MOVE }
    if (bigMove) {
        out.add("보유 종목과 ETF의 변동성, 손절 기준, 분할매수 기준을 다시 확인합니다.")
    }

    if (y10?.changeBp()?.abs()?.let { it >= YIELD_MOVE_BP } == true) {
        out.add("금리 민감 자산(성장주·장기채·리츠) 비중을 점검합니다.")
    }

    fx?.value?.let { v ->
        if (v >= FX_HIGH) out.add("환율이 높으면 달러 매수와 환전은 분할 접근이 유리한지 점검합니다.")
    }

    return out.distinct().take(4)
}
