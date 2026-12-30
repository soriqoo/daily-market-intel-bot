package com.dbot.dmib.config

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "app")
data class AppProperties(
    val timezone: String = "Asia/Seoul",
    val schedule: Schedule = Schedule(),
    val internalTest: InternalTest = InternalTest(),
    val ai: Ai = Ai(),
    val slack: Slack = Slack(),
) {
    data class Schedule(
        val cron: String = "0 0 8 * * *"
    )
    data class InternalTest(
        val enabled: Boolean = false
    )
    data class Ai(
        val enabled: Boolean = false,
        val provider: String = "gemini",
        val gemini: Provider = Provider(),
        val openai: Provider = Provider()
    ) {
        data class Provider(
            val apiKey: String = "",
            val model: String = ""
        )
    }
    data class Slack(
        val enabled: Boolean = false,
        val webhookUrl: String = ""
    )
}
