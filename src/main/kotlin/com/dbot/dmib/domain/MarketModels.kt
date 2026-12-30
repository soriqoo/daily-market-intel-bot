package com.dbot.dmib.domain

import java.math.BigDecimal
import java.time.LocalDate

/** 브리프가 다루는 지표. label 은 Slack·AI 프롬프트에 쓰는 표기. */
enum class MetricKey(val label: String) {
    SP500("S&P 500"),
    NASDAQ("Nasdaq"),
    USDKRW("USDKRW"),
    US10Y("US 10Y")
}

/** 소스가 알려 준 관측일(종가일·갱신일)과 값. 실행일이 아니다. */
data class Observation(
    val date: LocalDate,
    val value: BigDecimal
)

/** asOf 는 실행일이 아니라 소스의 관측일이다(주말·휴장일에는 실행일보다 과거). */
data class Metric(
    val key: MetricKey,
    val asOf: LocalDate,
    val value: BigDecimal,
    val prevValue: BigDecimal? = null
) {
    val change: BigDecimal? = prevValue?.let { value.subtract(it) }
    val changePct: BigDecimal? = prevValue?.takeIf { it != BigDecimal.ZERO }?.let {
        value.subtract(it).divide(it, 6, java.math.RoundingMode.HALF_UP).multiply(BigDecimal("100"))
    }
}

fun List<Metric>.of(key: MetricKey): Metric? = firstOrNull { it.key == key }
