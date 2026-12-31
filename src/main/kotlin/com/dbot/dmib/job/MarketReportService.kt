package com.dbot.dmib.job

import com.dbot.dmib.ai.LlmClient
import com.dbot.dmib.datasource.FredClient
import com.dbot.dmib.datasource.FxClient
import com.dbot.dmib.domain.Metric
import com.dbot.dmib.domain.MetricKey
import com.dbot.dmib.domain.of
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import reactor.core.publisher.Mono
import java.time.LocalDate

private val CORE_METRICS = listOf(MetricKey.SP500, MetricKey.NASDAQ, MetricKey.USDKRW, MetricKey.US10Y)

@Service
class MarketReportService(
    private val fx: FxClient,
    private val fred: FredClient,
    private val llm: LlmClient?
) {
    private val log = LoggerFactory.getLogger(javaClass)

    data class MetricResult(
        val metric: Metric?,
        val error: String?
    )

    data class ReportResult(
        val runDate: LocalDate,
        val metrics: List<Metric>,
        val errors: List<String>,
        /** 규칙 기반 본문. 중복 전송 판정은 이것만으로 한다(AI 문구는 호출마다 달라진다). */
        val baseText: String,
        val aiSection: String? = null
    ) {
        val slackText: String get() = aiSection?.let { "$baseText\n\n$it" } ?: baseText
    }

    fun buildReport(runDate: LocalDate): Mono<ReportResult> {
        val sp500 = fredMetric("SP500", MetricKey.SP500, "S&P500")
        val nasdaq = fredMetric("NASDAQCOM", MetricKey.NASDAQ, "Nasdaq")
        val y10 = fredMetric("DGS10", MetricKey.US10Y, "US10Y")
        val spread = fredMetric("T10Y2Y", MetricKey.US10Y2Y, "US10Y-2Y")
        val vix = fredMetric("VIXCLS", MetricKey.VIX, "VIX")
        val usdkrw = collect("USDKRW", fx.fetchUsdKrw().map { Metric(MetricKey.USDKRW, it.date, it.value, null) })

        return Mono.zip(sp500, nasdaq, usdkrw, y10, spread, vix)
            .flatMap { tuple ->
                val results = listOf(tuple.t1, tuple.t2, tuple.t3, tuple.t4, tuple.t5, tuple.t6)
                val metrics = results.mapNotNull { it.metric }
                val errors = results.mapNotNull { it.error }
                val baseText = formatSlack(runDate, metrics, errors)

                // 핵심 지표가 하나라도 빠진 날은 AI 를 부르지 않는다. 불완전한 데이터로 낸 해석은 숫자 없이도 틀릴 수 있다.
                // 보조 지표(VIX, 금리차)만 빠진 날은 남은 데이터로 부른다(프롬프트에 없는 지표는 언급 금지 규칙이 막는다).
                if (llm == null || CORE_METRICS.any { metrics.of(it) == null }) {
                    return@flatMap Mono.just(ReportResult(runDate, metrics, errors, baseText))
                }

                aiSection(llm, runDate, metrics)
                    .map { section -> ReportResult(runDate, metrics, errors, baseText, section) }
            }
    }

    /** AI 해설은 게이트를 통과할 때만 붙인다. 실패·탈락해도 규칙 기반 브리프는 그대로 나간다. */
    private fun aiSection(llm: LlmClient, runDate: LocalDate, metrics: List<Metric>): Mono<String> =
        llm.generateJson(buildAiPrompt(runDate, metrics))
            .map { json ->
                when (val review = reviewAiOutput(json, runDate, metrics)) {
                    is AiReview.Pass -> {
                        log.info("AI gate passed. date={}", runDate)
                        formatAiSection(review)
                    }

                    is AiReview.Reject -> {
                        log.warn("AI gate rejected. date={}, reason={}, output={}", runDate, review.reason, json.toString().take(1000))
                        formatAiSkipped("검증 실패 - ${review.reason}")
                    }
                }
            }
            .onErrorResume { e -> Mono.just(formatAiSkipped("호출 실패 - ${e.message ?: e.javaClass.simpleName}")) }

    private fun fredMetric(seriesId: String, key: MetricKey, label: String): Mono<MetricResult> =
        collect(label, fred.fetchLatestAndPrev(seriesId).map { (latest, prev) -> Metric(key, latest.date, latest.value, prev.value) })

    /** 지표 하나의 실패는 에러 문구로 바꿔 나머지 지표 전송을 막지 않는다(부분 실패 허용). */
    private fun collect(label: String, source: Mono<Metric>): Mono<MetricResult> =
        source.map { MetricResult(it, null) }
            .onErrorResume { e -> Mono.just(MetricResult(null, formatFetchError(label, e))) }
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
