package com.dbot.dmib.notify

import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.WebClientResponseException
import reactor.core.publisher.Mono

class SlackNotifier(
    private val webClient: WebClient,
    private val webhookUrl: String
) {
    fun send(text: String): Mono<Void> {
        val payload = mapOf("text" to text)
        return webClient.post().uri(webhookUrl)
            .bodyValue(payload)
            .retrieve()
            .bodyToMono(String::class.java)
            .then()
            .onErrorMap { e -> SlackSendException(describe(e)) }
    }

    /**
     * 웹훅 URL 은 그 자체가 비밀(받은 사람 누구나 채널에 글을 쓸 수 있다)이다.
     * WebClient 예외 메시지에는 요청 URL 이 통째로 들어가서, 그대로 두면 DB(job_run.error)·로그·모니터링 API 로 샌다.
     * 그래서 상태 코드와 예외 종류만 남기고, 원래 예외는 cause 로도 붙이지 않는다(스택 트레이스에 URL 이 다시 찍힌다).
     */
    private fun describe(e: Throwable): String =
        if (e is WebClientResponseException) "Slack webhook status=${e.statusCode.value()}"
        else "Slack webhook request failed: ${e.javaClass.simpleName}"
}

class SlackSendException(message: String) : RuntimeException(message, null, false, false)
