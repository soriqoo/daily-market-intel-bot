package com.dbot.dmib.datasource

import com.dbot.dmib.domain.Observation
import org.springframework.http.HttpHeaders
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.WebClientRequestException
import reactor.core.publisher.Mono
import reactor.util.retry.Retry
import java.time.Duration
import java.time.LocalDate

class FredClient(private val webClient: WebClient) {

    /**
     * FRED graph CSV에서 최신 관측값과 직전 유효 관측값을 관측일과 함께 가져온다.
     * 일부 장기 시계열은 전체 CSV 응답이 느려 최근 2년 범위만 조회한다.
     */
    fun fetchLatestAndPrev(seriesId: String): Mono<Pair<Observation, Observation>> {
        val url = fredGraphUrl(seriesId)

        return webClient.get()
            .uri(url)
            .header(HttpHeaders.ACCEPT, "text/csv,*/*")
            .header(HttpHeaders.USER_AGENT, "dmib-bot/1.0")
            .exchangeToMono { resp ->
                resp.bodyToMono(String::class.java).map { body ->
                    val status = resp.statusCode().value()
                    if (status !in 200..299) {
                        error("FRED status=$status for $seriesId")
                    }
                    parseLatestTwo(seriesId, body)
                }
            }
            .retryWhen(
                Retry.backoff(3, Duration.ofMillis(400))
                    .maxBackoff(Duration.ofSeconds(3))
                    .filter { it is WebClientRequestException }
            )
    }

    internal fun parseLatestTwo(seriesId: String, body: String): Pair<Observation, Observation> {
        val csv = body.trim()
        val okHeader = csv.startsWith("observation_date,") ||
            csv.startsWith("DATE,") ||
            csv.startsWith("Date,")

        if (!okHeader) {
            val snippet = csv.take(200).replace("\n", "\\n")
            error("FRED non-CSV for $seriesId, snippet=$snippet")
        }

        // 휴장일은 값이 비어 있거나 "." 이므로 건너뛴다. 그래서 직전 값은 "직전 거래일" 값이다.
        val rows = csv.lines()
            .drop(1)
            .mapNotNull { line ->
                val p = line.trim().split(",")
                if (p.size < 2 || p[1].isBlank() || p[1] == ".") null
                else Observation(LocalDate.parse(p[0]), p[1].toBigDecimal())
            }

        if (rows.size < 2) {
            val snippet = csv.take(200).replace("\n", "\\n")
            error("FRED CSV too short for $seriesId, snippet=$snippet")
        }

        return rows.last() to rows[rows.size - 2]
    }

    internal fun fredGraphUrl(seriesId: String, today: LocalDate = LocalDate.now()): String {
        val startDate = today.minusYears(2)
        return "https://fred.stlouisfed.org/graph/fredgraph.csv?id=$seriesId&cosd=$startDate"
    }
}
