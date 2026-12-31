package com.dbot.dmib.job

import com.dbot.dmib.domain.Metric
import com.dbot.dmib.domain.MetricKey
import com.dbot.dmib.domain.of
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
 * - VIX: 하루 ±15% 이상, 또는 20·30 선을 넘나든 날(20 이상은 불안, 30 이상은 공포 구간으로 흔히 본다)
 * - 10Y-2Y 금리차: 부호가 바뀐 날(역전 시작·해소). 역전은 경기 둔화 신호로 흔히 본다.
 */

private val INDEX_MOVE = BigDecimal("1.00")
private val YIELD_MOVE_BP = BigDecimal("10")
private val FX_HIGH = BigDecimal("1400")
private val FX_LOW = BigDecimal("1300")
private val VIX_MOVE_PCT = BigDecimal("15")
private val VIX_LEVELS = listOf(BigDecimal("20"), BigDecimal("30"))
private val MMDD = DateTimeFormatter.ofPattern("MM/dd")

internal fun LocalDate.mmdd(): String = format(MMDD)

/** 금리 계열 하루 변화(bp). 단위가 %(%p)라서 1%p = 100bp. */
internal fun Metric.changeBp(): BigDecimal? = change?.multiply(BigDecimal(100))?.setScale(0, RoundingMode.HALF_UP)

/*
 * 숫자 표기는 여기 한 곳에서 정한다. Slack 본문, AI 프롬프트, AI 출력 검증(허용 숫자 목록)이
 * 모두 같은 표기를 쓰므로, AI 가 원본과 다른 숫자를 쓰면 검증에서 걸린다.
 */
internal fun Metric.valueText(): String =
    value.setScale(if (key == MetricKey.USDKRW) 0 else 2, RoundingMode.HALF_UP).toPlainString()

internal fun Metric.deltaText(): String? = change?.setScale(2, RoundingMode.HALF_UP)?.toPlainString()

internal fun Metric.pctText(): String? = changePct?.setScale(2, RoundingMode.HALF_UP)?.toPlainString()

internal fun Metric.bpText(): String? = if (key.rate) changeBp()?.let(::signed) else null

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
    val sp = metrics.of(MetricKey.SP500)
    val nq = metrics.of(MetricKey.NASDAQ)
    val fx = metrics.of(MetricKey.USDKRW)
    val y10 = metrics.of(MetricKey.US10Y)
    val vix = metrics.of(MetricKey.VIX)
    val spread = metrics.of(MetricKey.US10Y2Y)

    fun pct(m: Metric): String = m.pctText()?.let { "$it%" } ?: "-"

    val usCloseDate = (sp ?: nq)?.asOf
    val headlineParts = buildList {
        sp?.changePct?.let { add("S&P ${directionSymbol(it)} ${pct(sp)}") }
        nq?.changePct?.let { add("Nasdaq ${directionSymbol(it)} ${pct(nq)}") }
        fx?.let { add("환율 ${it.valueText()}원") }
        y10?.let { add("10Y ${it.valueText()}%") }
    }
    val headline = if (headlineParts.isEmpty()) {
        "데이터 수집 중"
    } else {
        usCloseDate?.let { "${it.mmdd()} 종가 · " }.orEmpty() + headlineParts.joinToString(" | ")
    }

    fun line(key: MetricKey, m: Metric?, body: (Metric) -> String): String =
        m?.let { "• ${key.label}: ${body(it)}" } ?: "• ${key.label}: N/A"

    fun changeBody(m: Metric, unit: String) = "${m.valueText()}$unit (Δ ${m.deltaText() ?: "-"} / ${pct(m)}) · ${m.asOf.mmdd()}"
    fun indexBody(m: Metric) = changeBody(m, " pt")
    fun rateBody(m: Metric, unit: String) = "${m.valueText()} $unit${m.bpText()?.let { " (Δ ${it}bp)" }.orEmpty()} · ${m.asOf.mmdd()}"

    val metricLines = listOf(
        line(MetricKey.SP500, sp, ::indexBody),
        line(MetricKey.NASDAQ, nq, ::indexBody),
        line(MetricKey.USDKRW, fx) { "${it.valueText()} 원/달러 · ${it.asOf.mmdd()} 갱신" },
        line(MetricKey.US10Y, y10) { rateBody(it, "%") },
        line(MetricKey.US10Y2Y, spread) { rateBody(it, "%p") },
        line(MetricKey.VIX, vix) { changeBody(it, "") }
    )

    val interpretationLines = buildInterpretations(sp, nq, fx, y10, vix, spread)
        .ifEmpty { listOf("특이 신호 없음") }
        .map { "• $it" }

    val actionLines = buildActions(sp, nq, fx, y10, vix)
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

/** prev → value 사이에서 넘은 기준선과 방향(true = 위로). 여러 개를 넘었으면 가장 바깥 선. */
private fun crossedLevel(m: Metric, levels: List<BigDecimal>): Pair<BigDecimal, Boolean>? {
    val prev = m.prevValue ?: return null
    val up = levels.filter { prev < it && m.value >= it }.maxOrNull()
    val down = levels.filter { prev >= it && m.value < it }.minOrNull()
    return up?.let { it to true } ?: down?.let { it to false }
}

private fun Metric.vixSpike(): Boolean = changePct?.let { it.abs() >= VIX_MOVE_PCT } == true

internal fun buildInterpretations(
    sp: Metric?,
    nq: Metric?,
    fx: Metric?,
    y10: Metric?,
    vix: Metric? = null,
    spread: Metric? = null
): List<String> {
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

    vix?.let { m ->
        if (m.vixSpike()) {
            val pct = m.changePct!!
            val dir = if (pct.signum() > 0) "뛰어 시장 불안이 커졌습니다" else "떨어져 시장 불안이 누그러졌습니다"
            out.add("변동성 지수(VIX)가 하루 새 ${pct.abs().setScale(2, RoundingMode.HALF_UP).toPlainString()}% $dir.")
        }
        crossedLevel(m, VIX_LEVELS)?.let { (level, up) ->
            val zone = if (level >= BigDecimal("30")) "공포" else "불안"
            out.add(
                if (up) "VIX 가 ${level.toPlainString()}을 넘어 $zone 구간에 들어섰습니다."
                else "VIX 가 ${level.toPlainString()} 아래로 내려와 $zone 구간을 벗어났습니다."
            )
        }
    }

    spread?.let { m ->
        val prev = m.prevValue ?: return@let
        if (prev.signum() >= 0 && m.value.signum() < 0) out.add("장단기 금리차(10Y-2Y)가 마이너스로 돌아섰습니다(역전). 경기 둔화 신호로 흔히 해석합니다.")
        if (prev.signum() < 0 && m.value.signum() >= 0) out.add("장단기 금리차(10Y-2Y) 역전이 풀렸습니다.")
    }

    // ponytail: 환율은 직전 값이 없어 수준 기준이라 해당 구간에선 매일 반복된다. 전일 값을 저장하면 변화 기준으로 바꾼다.
    fx?.value?.let { v ->
        if (v >= FX_HIGH) out.add("원달러 환율이 1400원 이상이면 환차손과 변동성 관리가 더 중요해집니다.")
        if (v <= FX_LOW) out.add("원달러 환율이 1300원 아래면 환 부담이 완화된 구간으로 볼 수 있습니다.")
    }

    return out.distinct().take(4)
}

internal fun buildActions(sp: Metric?, nq: Metric?, fx: Metric?, y10: Metric?, vix: Metric? = null): List<String> {
    val out = mutableListOf<String>()

    val bigMove = listOfNotNull(sp?.changePct?.abs(), nq?.changePct?.abs()).any { it >= INDEX_MOVE }
    if (bigMove) {
        out.add("보유 종목과 ETF의 변동성, 손절 기준, 분할매수 기준을 다시 확인합니다.")
    }

    if (y10?.changeBp()?.abs()?.let { it >= YIELD_MOVE_BP } == true) {
        out.add("금리 민감 자산(성장주·장기채·리츠) 비중을 점검합니다.")
    }

    if (vix != null && (vix.vixSpike() && vix.changePct!!.signum() > 0 || crossedLevel(vix, VIX_LEVELS)?.second == true)) {
        out.add("변동성이 커진 구간이라 신규 매수는 한 번에 하지 말고 나눠서 할지 점검합니다.")
    }

    fx?.value?.let { v ->
        if (v >= FX_HIGH) out.add("환율이 높으면 달러 매수와 환전은 분할 접근이 유리한지 점검합니다.")
    }

    return out.distinct().take(4)
}
