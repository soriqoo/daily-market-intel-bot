package com.dbot.dmib.domain

import java.math.BigDecimal
import java.time.LocalDate

/**
 * 브리프가 다루는 지표. label 은 Slack·AI 프롬프트에 쓰는 표기.
 * rate 는 단위가 %(또는 %p)인 금리 계열이라 하루 변화를 bp 로 본다.
 */
enum class MetricKey(val label: String, val rate: Boolean = false) {
    SP500("S&P 500"),
    NASDAQ("Nasdaq"),
    USDKRW("USDKRW"),
    US10Y("US 10Y", rate = true),
    VIX("VIX"),
    US10Y2Y("10Y-2Y 금리차", rate = true)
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
    // 전일 값이 0 이면 등락률이 없다. BigDecimal("0.00") != ZERO(scale 까지 비교)라 signum 으로 본다.
    val changePct: BigDecimal? = prevValue?.takeIf { it.signum() != 0 }?.let {
        value.subtract(it).divide(it, 6, java.math.RoundingMode.HALF_UP).multiply(BigDecimal("100"))
    }
}

fun List<Metric>.of(key: MetricKey): Metric? = firstOrNull { it.key == key }
