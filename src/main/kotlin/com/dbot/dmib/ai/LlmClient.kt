package com.dbot.dmib.ai

import com.dbot.dmib.config.AppProperties
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.web.reactive.function.client.WebClient
import org.springframework.web.reactive.function.client.WebClientRequestException
import reactor.core.Exceptions
import reactor.core.publisher.Mono
import reactor.util.retry.Retry
import java.time.Duration

/**
 * 시장 브리프용 LLM 호출 계약.
 * 공급자는 `app.ai.provider` 로 하나를 고르고, 프롬프트·출력 스키마·후처리는 공급자와 무관하게 공유한다.
 */
interface LlmClient {
    /** 프롬프트를 보내고 모델이 낸 JSON 을 돌려준다. JSON 으로 읽히지 않으면 `rawText` 필드 하나짜리 객체. */
    fun generateJson(prompt: String): Mono<JsonNode>
}

/**
 * `app.ai.*` 설정으로 공급자를 고른다. 꺼져 있거나 설정이 잘못되면 null 을 돌려 AI 해설만 끈다.
 * AI 는 선택 기능이므로 설정 오류로 앱 기동(=규칙 기반 브리프)까지 막지 않는다.
 */
fun createLlmClient(webClient: WebClient, ai: AppProperties.Ai): LlmClient? {
    if (!ai.enabled) {
        log.info("AI commentary disabled (app.ai.enabled=false)")
        return null
    }

    fun AppProperties.Ai.Provider.usable() = apiKey.isNotBlank() && model.isNotBlank()
    val provider = when (ai.provider) {
        "gemini" -> ai.gemini
        "openai" -> ai.openai
        else -> null
    }
    if (provider == null || !provider.usable()) {
        log.warn("AI commentary disabled: provider '{}' is unknown or missing api key/model (gemini | openai)", ai.provider)
        return null
    }

    fun build(model: String): LlmClient =
        if (ai.provider == "gemini") GeminiClient(webClient, provider.apiKey, model) else OpenAiClient(webClient, provider.apiKey, model)

    val primary = build(provider.model)
    return if (provider.fallbackModel.isBlank() || provider.fallbackModel == provider.model) {
        primary
    } else {
        FallbackLlmClient(primary, build(provider.fallbackModel), provider.fallbackModel)
    }
}

/**
 * 기본 모델이 과부하(429·5xx 응답)로 재시도까지 실패한 날만 대체 모델로 한 번 더 시도한다.
 * 키·요청 오류(4xx)와 연결 오류(DNS·타임아웃)는 같은 호스트의 다른 모델로 바꿔도 낫지 않으므로 대체하지 않는다.
 */
class FallbackLlmClient(
    private val primary: LlmClient,
    private val fallback: LlmClient,
    private val fallbackModel: String
) : LlmClient {
    override fun generateJson(prompt: String): Mono<JsonNode> =
        primary.generateJson(prompt).onErrorResume({ it.overloadStatus() != null }) { primaryError ->
            val status = primaryError.overloadStatus()
            log.warn("Primary model overloaded (status={}), trying fallback model={}", status, fallbackModel)
            // 대체도 실패하면 Slack 에는 두 실패를 함께 보여 준다. 대체 쪽 404 만 보이면 설정 오류로 오해하기 쉽다.
            fallback.generateJson(prompt).onErrorMap { e ->
                IllegalStateException("기본 모델 과부하(status=$status) 후 대체 모델 $fallbackModel 도 실패: ${e.rootLlmError().message}", e)
            }
        }

    private fun Throwable.rootLlmError(): Throwable = if (Exceptions.isRetryExhausted(this)) cause ?: this else this

    private fun Throwable.overloadStatus(): Int? =
        (rootLlmError() as? LlmApiException)?.statusCode?.takeIf { it == 429 || it in 500..599 }
}

class LlmApiException(
    val provider: String,
    val statusCode: Int,
    val responseBody: String
) : RuntimeException("$provider status=$statusCode") // 본문은 키 일부·계정 정보가 섞일 수 있어 message 에 넣지 않는다(로그에서만 읽음)

internal fun Throwable.isRetryableLlmError(): Boolean =
    this is WebClientRequestException || (this is LlmApiException && (statusCode == 429 || statusCode in 500..599))

internal fun String.toErrorSnippet(maxLength: Int = 300): String =
    replace("\r", "")
        .replace("\n", "\\n")
        .take(maxLength)

private val om = jacksonObjectMapper()
private val log = LoggerFactory.getLogger(LlmClient::class.java)

/** 모델 출력 텍스트에서 코드펜스를 걷어내고 JSON 객체로 읽는다. 객체가 아니면(빈 값·배열·문장) 원문을 `rawText` 로 감싼다. */
internal fun parseModelJson(text: String): JsonNode {
    val cleaned = text.trim()
        .removePrefix("```json")
        .removePrefix("```")
        .removeSuffix("```")
        .trim()
        .removePrefix("json")
        .trim()

    val parsed = runCatching { om.readTree(cleaned) }.getOrNull()
    return if (parsed != null && parsed.isObject) parsed else om.createObjectNode().put("rawText", cleaned)
}

/**
 * 공급자 공통 호출 흐름: POST → 상태 확인 → 응답에서 텍스트 추출 → JSON 파싱.
 * 일시 오류(연결 오류, 429, 5xx)만 최대 3회 재시도한다.
 */
internal fun WebClient.postForModelJson(
    provider: String,
    model: String,
    uri: String,
    headers: (HttpHeaders) -> Unit,
    body: Any,
    extractText: (JsonNode) -> String?
): Mono<JsonNode> =
    post()
        .uri(uri)
        .contentType(MediaType.APPLICATION_JSON)
        .header(HttpHeaders.USER_AGENT, "dmib-bot/1.0")
        .headers(headers)
        .bodyValue(body)
        .exchangeToMono { resp ->
            resp.bodyToMono(String::class.java)
                .defaultIfEmpty("")
                .flatMap { responseBody ->
                    val status = resp.statusCode().value()
                    if (status !in 200..299) {
                        return@flatMap Mono.error<JsonNode>(
                            LlmApiException(provider, status, responseBody.toErrorSnippet())
                        )
                    }

                    try {
                        Mono.just(om.readTree(responseBody))
                    } catch (e: Exception) {
                        Mono.error(IllegalStateException("$provider response parse failed", e))
                    }
                }
        }
        .map { root ->
            val text = extractText(root) ?: error("$provider response missing text")
            parseModelJson(text)
        }
        .retryWhen(
            Retry.backoff(3, Duration.ofMillis(500))
                .maxBackoff(Duration.ofSeconds(5))
                .filter { it.isRetryableLlmError() }
                .doBeforeRetry { signal ->
                    log.warn(
                        "Retrying {} call. attempt={}, model={}, {}",
                        provider, signal.totalRetries() + 1, model, signal.failure().describe()
                    )
                }
        )
        .doOnError { e -> log.warn("{} call failed. model={}, {}", provider, model, e.describe()) }

private fun Throwable.describe(): String =
    if (this is LlmApiException) "status=$statusCode, body=$responseBody"
    else "err=${message ?: javaClass.simpleName}"
