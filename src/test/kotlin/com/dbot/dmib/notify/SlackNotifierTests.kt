package com.dbot.dmib.notify

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.web.reactive.function.client.WebClient
import java.net.InetSocketAddress
import java.time.Duration

/** 전송 실패 메시지에 웹훅 URL(비밀)이 남지 않는지 확인한다. */
class SlackNotifierTests {

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/services/T000/B000/secret-token") { ex ->
            ex.sendResponseHeaders(404, -1)
            ex.close()
        }
        start()
    }

    @AfterEach
    fun stop() = server.stop(0)

    private fun failureOf(url: String): Throwable {
        val notifier = SlackNotifier(WebClient.create(), url)
        return assertThrows(SlackSendException::class.java) { notifier.send("hi").block(Duration.ofSeconds(5)) }
    }

    @Test
    fun `http error keeps only the status`() {
        val e = failureOf("http://127.0.0.1:${server.address.port}/services/T000/B000/secret-token")

        assertEquals("Slack webhook status=404", e.message)
        assertNull(e.cause)
        assertFalse(e.stackTraceToString().contains("secret-token"))
    }

    @Test
    fun `connection error keeps only the exception type`() {
        server.stop(0)
        val e = failureOf("http://127.0.0.1:${server.address.port}/services/T000/B000/secret-token")

        assertFalse(e.message!!.contains("secret-token"), e.message)
        assertFalse(e.stackTraceToString().contains("secret-token"))
    }
}
