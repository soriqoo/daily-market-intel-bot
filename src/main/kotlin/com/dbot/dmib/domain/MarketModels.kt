package com.dbot.dmib.domain

import java.math.BigDecimal
import java.time.LocalDate

enum class MetricType { INDEX, FX, YIELD }

/** 소스가 알려 준 관측일(종가일·갱신일)과 값. 실행일이 아니다. */
data class Observation(
    val date: LocalDate,
    val value: BigDecimal
)

/** asOf 는 실행일이 아니라 소스의 관측일이다(주말·휴장일에는 실행일보다 과거). */
data class Metric(
    val name: String,
    val type: MetricType,
    val asOf: LocalDate,
    val value: BigDecimal,
    val prevValue: BigDecimal? = null
) {
    val change: BigDecimal? = prevValue?.let { value.subtract(it) }
    val changePct: BigDecimal? = prevValue?.takeIf { it != BigDecimal.ZERO }?.let {
        value.subtract(it).divide(it, 6, java.math.RoundingMode.HALF_UP).multiply(BigDecimal("100"))
    }
}


