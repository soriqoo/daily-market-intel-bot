package com.dbot.dmib

import com.dbot.dmib.ai.LlmClient
import com.dbot.dmib.ai.createLlmClient
import com.dbot.dmib.config.AppProperties
import com.dbot.dmib.datasource.FredClient
import com.dbot.dmib.datasource.FxClient
import com.dbot.dmib.notify.SlackNotifier
import com.dbot.dmib.store.MonitorAlertStore
import com.dbot.dmib.store.RunStore
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.web.reactive.function.client.WebClient
import java.time.ZoneId

@EnableScheduling
@EnableConfigurationProperties(AppProperties::class)
@SpringBootApplication
class DailyMarketIntelBotApplication {

	// === Data sources ===
	@Bean
	fun fxClient(wc: WebClient, props: AppProperties) = FxClient(wc, ZoneId.of(props.timezone))

	@Bean
	fun fredClient(wc: WebClient) = FredClient(wc)

	// === LLM (app.ai.enabled / app.ai.provider 로 결정, 꺼지면 null) ===
	@Bean
	fun llmClient(wc: WebClient, props: AppProperties): LlmClient? =
		createLlmClient(wc, props.ai)

	// === Slack (conditional) ===
	@Bean
	@ConditionalOnProperty(prefix = "app.slack", name = ["enabled"], havingValue = "true")
	fun slackNotifier(
		wc: WebClient,
		@Value("\${app.slack.webhookUrl}") url: String
	) = SlackNotifier(wc, url)

	// === Store ===
	@Bean
	fun runStore(jdbc: JdbcTemplate) = RunStore(jdbc)

	@Bean
	fun monitorAlertStore(jdbc: JdbcTemplate) = MonitorAlertStore(jdbc)
}

fun main(args: Array<String>) {
	runApplication<DailyMarketIntelBotApplication>(*args)
}
