package io.jaiclaw.channel.telegram

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.jaiclaw.channel.ChannelMessage
import io.jaiclaw.channel.ChannelMessageHandler
import io.jaiclaw.channel.DeliveryResult
import io.jaiclaw.gateway.WebhookDispatcher
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The Bot API root is configurable: every call (getUpdates, deleteWebhook, sendMessage,
 * getFile, file download) goes to {@code apiBaseUrl}, never to api.telegram.org.
 */
class TelegramApiBaseUrlSpec extends Specification {

    HttpServer server
    List<String> paths = new CopyOnWriteArrayList<>()
    CountDownLatch gotUpdates = new CountDownLatch(1)
    volatile boolean updateServed = false

    def setup() {
        server = HttpServer.create(new InetSocketAddress(InetAddress.loopbackAddress, 0), 0)
        server.createContext("/") { HttpExchange ex ->
            String path = ex.requestURI.path
            paths << path
            String body
            if (path.endsWith("/getUpdates")) {
                gotUpdates.countDown()
                if (!updateServed) {
                    updateServed = true
                    body = '{"ok":true,"result":[{"update_id":7,"message":{"message_id":1,' +
                            '"from":{"id":111},"chat":{"id":222},"text":"hi via stub"}}]}'
                } else {
                    body = '{"ok":true,"result":[]}'
                }
            } else if (path.endsWith("/sendMessage")) {
                body = '{"ok":true,"result":{"message_id":42}}'
            } else if (path.endsWith("/getFile")) {
                body = '{"ok":true,"result":{"file_path":"docs/a.txt"}}'
            } else if (path.contains("/file/bot")) {
                body = 'FILE-BYTES'
            } else {
                body = '{"ok":true,"result":true}'
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.length)
            ex.responseBody.withCloseable { it.write(bytes) }
        }
        server.start()
    }

    def cleanup() {
        server?.stop(0)
    }

    private String base(String suffix = "") {
        "http://127.0.0.1:${server.address.port}" + suffix
    }

    private TelegramConfig config(String apiBaseUrl) {
        TelegramConfig.builder()
                .botToken("TEST:TOKEN").enabled(true).pollingTimeoutSeconds(1)
                .apiBaseUrl(apiBaseUrl).build()
    }

    def "default base URL is the public Bot API and a trailing slash is trimmed"() {
        expect:
        new TelegramConfig("t", "", true).apiBaseUrl() == "https://api.telegram.org"
        new TelegramConfig("t", "", true).botApiUrl("getMe") == "https://api.telegram.org/bott/getMe"
        config("http://localhost:9//").apiBaseUrl() == "http://localhost:9"
        config("http://localhost:9/").fileDownloadUrl("a/b.png") == "http://localhost:9/file/botTEST:TOKEN/a/b.png"
    }

    def "native polling and sendMessage go to the configured base URL"() {
        given:
        def received = new CopyOnWriteArrayList<ChannelMessage>()
        def delivered = new CountDownLatch(1)
        def httpClient = new JdkHttpClientTelegramHttpClient(1)
        def adapter = new TelegramAdapter(config(base("/")), new WebhookDispatcher(), httpClient,
                new NativeTelegramPollingStrategy(httpClient))

        when:
        adapter.start({ ChannelMessage m -> received << m; delivered.countDown() } as ChannelMessageHandler)
        def ok = delivered.await(10, TimeUnit.SECONDS)
        DeliveryResult sent = adapter.sendText("222", "hello")

        then:
        ok
        received[0].content() == "hi via stub"
        sent instanceof DeliveryResult.Success
        (sent as DeliveryResult.Success).platformMessageId() == "42"
        paths.contains("/botTEST:TOKEN/deleteWebhook")
        paths.contains("/botTEST:TOKEN/getUpdates")
        paths.contains("/botTEST:TOKEN/sendMessage")

        cleanup:
        adapter.stop()
    }

    def "file downloads use <base>/file/bot<token>/<path>"() {
        given:
        def adapter = new TelegramAdapter(config(base()), new WebhookDispatcher(),
                new JdkHttpClientTelegramHttpClient(1))

        when:
        byte[] bytes = adapter.downloadFile("F1")

        then:
        new String(bytes, StandardCharsets.UTF_8) == "FILE-BYTES"
        paths.contains("/botTEST:TOKEN/getFile")
        paths.contains("/file/botTEST:TOKEN/docs/a.txt")
    }
}
