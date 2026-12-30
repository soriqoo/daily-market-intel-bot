package com.dbot.dmib.datasource

import com.dbot.dmib.domain.Observation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.web.reactive.function.client.WebClient
import java.math.BigDecimal
import java.time.LocalDate

class FredClientTests {

    @Test
    fun `builds recent-range FRED graph CSV URL`() {
        val client = FredClient(WebClient.builder().build())

        val url = client.fredGraphUrl("NASDAQCOM", LocalDate.of(2026, 6, 15))

        assertEquals(
            "https://fred.stlouisfed.org/graph/fredgraph.csv?id=NASDAQCOM&cosd=2024-06-15",
            url
        )
    }

    @Test
    fun `keeps observation dates and skips holiday rows`() {
        val csv = """
            observation_date,SP500
            2026-12-23,7300.10
            2026-12-24,7318.07
            2026-12-25,
            2026-12-26,7378.44
        """.trimIndent()

        val (latest, prev) = FredClient(WebClient.builder().build()).parseLatestTwo("SP500", csv)

        assertEquals(Observation(LocalDate.of(2026, 12, 26), BigDecimal("7378.44")), latest)
        assertEquals(Observation(LocalDate.of(2026, 12, 24), BigDecimal("7318.07")), prev)
    }
}
