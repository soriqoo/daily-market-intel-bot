package com.dbot.dmib.job

import com.dbot.dmib.domain.Metric
import com.fasterxml.jackson.databind.JsonNode
import java.math.BigDecimal
import java.time.LocalDate

/*
 * AI 해설: 프롬프트 → 출력 검증(게이트) → Slack 섹션.
 *
 * 원칙: 틀릴 바엔 안 보낸다. 검증을 통과하지 못하면 AI 해설 전체를 빼고 이유 한 줄만 남긴다.
 * 검증 항목
 * 1. 형식: JSON 객체, signal ∈ {긍정, 중립, 부정}, summary/risks/actionItems 는 비어 있지 않은 문자열 1~3개
 * 2. 숫자: 문장 속 모든 숫자가 프롬프트에 준 원본 표기(sourceFigures), 지표 이름 속 숫자(S&P 500, 10Y),
 *    관측일·브리핑 날짜의 연/월/일 중 하나여야 한다. 반올림·근사·지어낸 수치("3대 지수" 등)는 여기서 걸린다.
 *    부호를 붙여 쓴 숫자(-1bp)는 부호까지 원본과 같아야 한다. 부호 없이 쓴 숫자(1bp 하락)는 크기만 본다.
 *
 * ponytail: 숫자 없이 틀린 서술(예: 하락을 "상승"으로)은 못 잡는다. 필요해지면 지표별 방향 필드를 받아 changePct 부호와 대조한다.
 * ponytail: 작은 정수(예: 3)가 우연히 관측일의 '일'과 같으면 통과한다. 오탐보다 미탐이 드문 쪽이라 감수한다.
 */

private val SIGNALS = setOf("긍정", "중립", "부정")
// 숫자 바로 앞의 +/- 는 부호로 읽는다. 단 숫자 뒤에 붙은 하이픈(2026-12-26)은 부호가 아니다.
private val NUMBER = Regex("""(?:(?<![\d.])[+\-−])?\d[\d,]*(?:\.\d+)?""")
private const val MAX_ITEMS = 3

private fun numbers(text: String): List<String> = NUMBER.findAll(text).map { it.value }.toList()

internal sealed interface AiReview {
    data class Pass(
        val signal: String,
        val summary: List<String>,
        val risks: List<String>,
        val actions: List<String>
    ) : AiReview

    data class Reject(val reason: String) : AiReview
}

/**
 * 프롬프트에 주는 숫자이자 게이트가 허용하는 숫자. 두 곳이 같은 목록을 써야 어긋나지 않는다.
 * 10년물은 등락률(%)·전일 대비(%p)를 빼고 bp 만 준다. "금리 0.20% 상승"은 20bp 로 오해되기 쉽다.
 */
internal fun Metric.sourceFigures(): List<String> =
    if (key.rate) {
        listOfNotNull("값 ${valueText()}", bpText()?.let { "변화 ${it}bp" })
    } else {
        listOfNotNull("값 ${valueText()}", deltaText()?.let { "전일 대비 $it" }, pctText()?.let { "등락률 $it%" })
    }

internal fun buildAiPrompt(runDate: LocalDate, metrics: List<Metric>): String {
    val data = metrics.map { m -> m.sourceFigures().joinToString(", ", prefix = "- ${m.key.label} (관측일 ${m.asOf}): ") }

    return (
        listOf(
            "너는 한국 개인 투자자를 위한 아침 시장 브리핑 도우미다.",
            "아래 데이터만 근거로 짧고 보수적으로 해석하라. 수치는 브리핑 본문에 이미 있으므로, 수치를 다시 읽지 말고 그 의미를 설명하라.",
            "",
            "반드시 아래 JSON 형식만 출력하라. 설명 문장은 추가하지 마라.",
            """{"signal": "긍정|중립|부정 중 하나", "summary": ["핵심 요약"], "risks": ["리스크 요인"], "actionItems": ["행동 제안"]}""",
            "summary, risks, actionItems 는 각각 1개 이상 3개 이하로 쓴다.",
            "- summary: 지표 사이의 관계를 해석한다(예: 지수 간 강약 차이, 금리와 주가가 같은 방향인지 반대 방향인지, 주가 움직임과 VIX 가 맞물리는지). 지표별 등락을 하나씩 나열하지 않는다.",
            "- risks: 오늘 데이터의 움직임에서 직접 이어지는 위험만 쓴다.",
            "- actionItems: 오늘 데이터 기준으로 무엇을 확인하면 좋은지 구체적으로 쓴다. '변동성에 대비', '차분하게 지켜본다' 같은 어느 날에나 맞는 일반론은 쓰지 않는다.",
            "",
            "브리핑 날짜: $runDate",
            "시장 데이터 (관측일은 브리핑 날짜보다 과거일 수 있다):",
            "(VIX 는 미국 증시 변동성 지수로 높을수록 시장 불안이 크다. 10Y-2Y 금리차는 10년물 금리에서 2년물 금리를 뺀 값(%p)이고, 마이너스면 장단기 금리 역전이다.)"
        ) + data + listOf(
            "",
            "규칙:",
            "- 숫자를 쓸 때는 위 데이터에 적힌 표기를 그대로만 쓴다. 반올림·근사(약, ~대)·새 숫자(개수, 다른 지표)는 쓰지 않는다. 숫자 없이 써도 된다.",
            "- 데이터의 항목 이름(값, 전일 대비, 등락률, 변화)을 문장에 그대로 옮기지 않는다. 예: '등락률 X%로 내렸다'가 아니라 'X% 내렸다'처럼 자연스럽게 쓴다.",
            "- 위 데이터에 없는 지표·사실(다른 지수, 뉴스, 일정)은 언급하지 않는다.",
            "- 관측일이 브리핑 날짜보다 과거면 '오늘'이 아니라 해당 관측일의 움직임으로 서술한다.",
            "- 투자 수익을 보장하는 표현은 금지한다.",
            "- 초보 투자자도 이해할 수 있는 쉬운 한국어로 작성한다."
        )
        ).joinToString("\n")
}

internal fun reviewAiOutput(json: JsonNode, runDate: LocalDate, metrics: List<Metric>): AiReview {
    if (!json.isObject || json.has("rawText")) return AiReview.Reject("JSON 형식이 아님")

    val signal = json["signal"]?.textValue()?.trim()
    if (signal == null || signal !in SIGNALS) return AiReview.Reject("signal 값이 허용 범위 밖")

    fun items(field: String): List<String>? =
        json[field]
            ?.takeIf { node -> node.isArray && node.size() in 1..MAX_ITEMS && node.all { it.isTextual && it.textValue().isNotBlank() } }
            ?.map { it.textValue().trim() }

    val summary = items("summary") ?: return AiReview.Reject("summary 형식 오류")
    val risks = items("risks") ?: return AiReview.Reject("risks 형식 오류")
    val actions = items("actionItems") ?: return AiReview.Reject("actionItems 형식 오류")

    val allowed = allowedNumbers(runDate, metrics)
    val unknown = (summary + risks + actions)
        .flatMap(::numbers)
        .firstOrNull { !allowed.permits(it) }
    if (unknown != null) return AiReview.Reject("원본에 없는 숫자 '$unknown'")

    return AiReview.Pass(signal, summary, risks, actions)
}

internal class AllowedNumbers(private val signed: Set<BigDecimal>) {
    private val magnitudes = signed.map { it.abs() }.toSet()

    /** 부호 있는 토큰은 부호까지, 부호 없는 토큰은 크기만 맞으면 허용한다. */
    fun permits(token: String): Boolean {
        val n = token.replace("−", "-").replace(",", "").toBigDecimal().stripTrailingZeros()
        return if (token[0] in "+-−") n in signed else n in magnitudes
    }
}

internal fun allowedNumbers(runDate: LocalDate, metrics: List<Metric>): AllowedNumbers {
    fun parse(text: String) = numbers(text).map { it.replace(",", "").toBigDecimal() }
    val dateParts = (metrics.map { it.asOf } + runDate).flatMap { listOf(it.year, it.monthValue, it.dayOfMonth) }

    // 지표 이름 속 숫자는 크기만 허용한다. "10Y-2Y" 의 '-2' 를 부호 있는 숫자로 허용하면 지어낸 "-2bp" 가 통과한다.
    val values = metrics.flatMap { it.sourceFigures().flatMap(::parse) + parse(it.key.label).map(BigDecimal::abs) } +
        dateParts.map { it.toBigDecimal() }
    return AllowedNumbers(values.map { it.stripTrailingZeros() }.toSet())
}

/**
 * Slack mrkdwn 은 `<...>` 를 링크·멘션(<!channel>, <@U..>, <http://..|텍스트>)으로 해석한다.
 * 모델이 쓴 문장은 신뢰할 수 없는 입력이므로 Slack 이 요구하는 세 글자만 이스케이프해 글자 그대로 보이게 한다.
 */
internal fun slackEscape(text: String): String =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

internal fun formatAiSection(review: AiReview.Pass): String {
    fun bullets(items: List<String>) = items.map { "• ${slackEscape(it)}" }

    return buildList {
        add(":robot_face: *AI Analysis*")
        add("")
        add(":compass: *오늘 시장 신호*")
        add("• *${review.signal}*")
        add("")
        add(":pushpin: *핵심 요약*")
        addAll(bullets(review.summary))
        add("")
        add(":warning: *리스크 요인*")
        addAll(bullets(review.risks))
        add("")
        add(":dart: *행동 제안*")
        addAll(bullets(review.actions))
    }.joinToString("\n")
}

internal fun formatAiSkipped(reason: String): String =
    ":robot_face: *AI Analysis*\n• AI 해설 생략: ${slackEscape(reason)}"
