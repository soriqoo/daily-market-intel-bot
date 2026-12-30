package com.dbot.dmib.datasource

import com.dbot.dmib.domain.Observation
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.web.reactive.function.client.WebClient
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class FxClientTests {

    private val client = FxClient(WebClient.builder().build(), ZoneId.of("Asia/Seoul"))
    private val om = jacksonObjectMapper()

    @Test
    fun `uses source update time as observation date in app timezone`() {
        // 2026-12-28 23:30 UTC = 2026-12-29 08:30 KST
        val updated = Instant.parse("2026-12-28T23:30:00Z").epochSecond
        val node = om.readTree("""{"time_last_update_unix":$updated,"rates":{"KRW":1335.42}}""")

        assertEquals(Observation(LocalDate.of(2026, 12, 29), BigDecimal("1335.42")), client.parseUsdKrw(node))
    }

    @Test
    fun `missing update time fails instead of pretending today`() {
        val node = om.readTree("""{"rates":{"KRW":1335.42}}""")

        assertThrows<IllegalStateException> { client.parseUsdKrw(node) }
    }
}
