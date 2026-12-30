package com.dbot.dmib.job

import com.dbot.dmib.ai.LlmClient
import com.dbot.dmib.datasource.FredClient
import com.dbot.dmib.datasource.FxClient
import com.dbot.dmib.domain.Metric
import com.dbot.dmib.domain.MetricType
import com.fasterxml.jackson.databind.JsonNode
import org.springframework.stereotype.Service
import reactor.core.publisher.Mono
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

@Service
class MarketReportService(
    private val fx: FxClient,
    private val fred: FredClient,
    private val llm: LlmClient?
) {

    data class MetricResult(
        val metric: Metric?,
        val error: String?
    )

    data class ReportResult(
        val runDate: LocalDate,
        val metrics: List<Metric>,
        val errors: List<String>,
        val slackText: String
    )

    fun buildReport(runDate: LocalDate): Mono<ReportResult> {
        val sp500 = fredMetric("SP500", SP500, MetricType.INDEX, "S&P500")
        val nasdaq = fredMetric("NASDAQCOM", NASDAQ, MetricType.INDEX, "Nasdaq")
        val y10 = fredMetric("DGS10", US10Y, MetricType.YIELD, "US10Y")
        val usdkrw = collect("USDKRW", fx.fetchUsdKrw().map { Metric(USDKRW, MetricType.FX, it.date, it.value, null) })

        return Mono.zip(sp500, nasdaq, usdkrw, y10)
            .flatMap { tuple ->
                val results = listOf(tuple.t1, tuple.t2, tuple.t3, tuple.t4)
                val metrics = results.mapNotNull { it.metric }
                val errors = results.mapNotNull { it.error }
                val baseText = formatSlack(runDate, metrics, errors)

                if (llm == null || !shouldCallAi(metrics)) {
                    return@flatMap Mono.just(ReportResult(runDate, metrics, errors, baseText))
                }

                val prompt = buildAiPrompt(runDate, metrics)

                llm.generateJson(prompt)
                    .map { aiJson ->
                        val aiSection = formatAiSection(aiJson)
                        ReportResult(runDate, metrics, errors, "$baseText\n\n$aiSection")
                    }
                    .onErrorResume { e ->
                        Mono.just(
                            ReportResult(
                                runDate = runDate,
                                metrics = metrics,
                                errors = errors,
                                slackText = "$baseText\n\n:warning: *AI Analysis*\n- AI 분석 호출 실패: ${e.message ?: e.javaClass.simpleName}"
                            )
                        )
                    }
            }
    }

    private fun fredMetric(seriesId: String, name: String, type: MetricType, label: String): Mono<MetricResult> =
        collect(label, fred.fetchLatestAndPrev(seriesId).map { (latest, prev) -> Metric(name, type, latest.date, latest.value, prev.value) })

    /** 지표 하나의 실패는 에러 문구로 바꿔 나머지 지표 전송을 막지 않는다(부분 실패 허용). */
    private fun collect(label: String, source: Mono<Metric>): Mono<MetricResult> =
        source.map { MetricResult(it, null) }
            .onErrorResume { e -> Mono.just(MetricResult(null, formatFetchError(label, e))) }

    private fun shouldCallAi(metrics: List<Metric>): Boolean {
        val sp = metrics.find { it.name == SP500 }
        val nq = metrics.find { it.name == NASDAQ }
        val fx = metrics.find { it.name == USDKRW }
        val y10 = metrics.find { it.name == US10Y }

        val bigMove = listOfNotNull(sp?.changePct?.abs(), nq?.changePct?.abs())
            .any { it >= BigDecimal("1.20") }
        val highFx = fx?.value?.let { it >= BigDecimal("1450") } ?: false
        val highY10 = y10?.value?.let { it >= BigDecimal("4.30") } ?: false

        return bigMove || highFx || highY10
    }

    private fun buildAiPrompt(runDate: LocalDate, metrics: List<Metric>): String {
        val lines = metrics.joinToString("\n") { m ->
            val pct = m.changePct?.setScale(2, RoundingMode.HALF_UP)?.toPlainString()?.let { "$it%" } ?: "N/A"
            val change = m.change?.setScale(2, RoundingMode.HALF_UP)?.toPlainString() ?: "N/A"
            "${m.name} (asOf=${m.asOf}): value=${m.value}, change=$change, changePct=$pct"
        }

        return """
        너는 한국 개인 투자자를 위한 아침 시장 브리핑 도우미다.
        아래 데이터를 기반으로 짧고 보수적으로 해석하라.

        반드시 아래 JSON 형식만 출력하라. 설명 문장은 추가하지 마라.
        {
          "signal": "긍정 | 중립 | 부정 중 하나",
          "summary": ["3개 이내의 핵심 요약"],
          "risks": ["3개 이내의 리스크 요약"],
          "actionItems": ["3개 이내의 실천 가능한 행동 제안"]
        }

        시장 데이터
        브리핑 날짜: $runDate (각 지표의 asOf 는 실제 관측일이며 브리핑 날짜보다 과거일 수 있다)
        $lines

        규칙:
        - 숫자 해석은 간결하고 과장 없이 작성한다.
        - asOf 가 브리핑 날짜보다 과거면 "오늘"이 아니라 해당 관측일의 움직임으로 서술한다.
        - 투자 수익을 보장하는 표현은 금지한다.
        - 초보 투자자도 이해할 수 있는 쉬운 한국어로 작성한다.
        """.trimIndent()
    }

    private fun formatAiSection(aiJson: JsonNode): String {
        val raw = aiJson["rawText"]?.asText()
        if (!raw.isNullOrBlank()) {
            return listOf(
                ":robot_face: *AI Analysis*",
                "• $raw"
            ).joinToString("\n")
        }

        val signal = aiJson["signal"]?.asText() ?: "중립"
        val summary = aiJson["summary"]?.mapNotNull { it.asText() }?.take(3).orEmpty()
        val risks = aiJson["risks"]?.mapNotNull { it.asText() }?.take(3).orEmpty()
        val actions = aiJson["actionItems"]?.mapNotNull { it.asText() }?.take(3).orEmpty()

        fun bullets(items: List<String>, emptyText: String): List<String> =
            if (items.isEmpty()) listOf("• $emptyText") else items.map { "• $it" }

        return buildList {
            add(":robot_face: *AI Analysis*")
            add("")
            add(":compass: *오늘 시장 신호*")
            add("• *$signal*")
            add("")
            add(":pushpin: *핵심 요약*")
            addAll(bullets(summary, "요약 없음"))
            add("")
            add(":warning: *리스크 요인*")
            addAll(bullets(risks, "리스크 없음"))
            add("")
            add(":dart: *행동 제안*")
            addAll(bullets(actions, "행동 제안 없음"))
        }.joinToString("\n")
    }
}

internal fun formatFetchError(source: String, error: Throwable): String {
    val rawMessage = error.message ?: error.javaClass.simpleName
    val friendlyMessage = when {
        rawMessage.contains("Retries exhausted", ignoreCase = true) ->
            "응답 지연으로 재시도 3회 후 실패"

        rawMessage.contains("ReadTimeout", ignoreCase = true) ->
            "응답 지연(timeout)으로 실패"

        rawMessage.contains("ConnectTimeout", ignoreCase = true) ->
            "연결 지연(timeout)으로 실패"

        rawMessage.contains("UnknownHost", ignoreCase = true) ->
            "호스트 주소를 찾지 못해 실패"

        else -> rawMessage
    }

    return "$source fetch failed: $friendlyMessage"
}
