package io.jaiclaw.gateway

import io.jaiclaw.agent.AgentRuntime
import io.jaiclaw.config.ErrorMessages
import io.jaiclaw.core.model.AssistantMessage
import org.springframework.http.HttpStatus
import spock.lang.Specification

import java.time.Instant

/**
 * POST /api/chat tells a failed run from an answer through the {@code error} field, not the
 * text (docs/issues/agent-error-reply-leaks-provider-message.md).
 */
class GatewayControllerChatSpec extends Specification {

    GatewayService gatewayService = Mock() {
        resolveTenant(_) >> Optional.empty()
    }
    GatewayController controller = new GatewayController(gatewayService, Mock(WebhookDispatcher))

    private static GatewayController.ChatRequest request(String content) {
        new GatewayController.ChatRequest(content, null, null, null)
    }

    def "a failed run answers 200 with the plain sentence and error=#kind"() {
        given:
        gatewayService.handleSync(_, _, _, _) >> AssistantMessage.builder()
                .id("m1").timestamp(Instant.now())
                .content(sentence).modelId("error")
                .metadata([(AgentRuntime.ERROR_METADATA_KEY): kind])
                .build()

        when:
        def response = controller.chat(request("hello"), [:])

        then:
        response.statusCode == HttpStatus.OK
        response.body.error() == kind
        response.body.content() == sentence

        where:
        kind       | sentence
        "provider" | ErrorMessages.DEFAULT.providerError()
        "general"  | ErrorMessages.DEFAULT.generalError()
    }

    def "a successful run has no error and its content unchanged"() {
        given:
        gatewayService.handleSync(_, _, _, _) >> new AssistantMessage("m2", "Paris.", "claude")

        when:
        def response = controller.chat(request("capital of France?"), [:])

        then:
        response.statusCode == HttpStatus.OK
        response.body.error() == null
        response.body.content() == "Paris."
        response.body.id() == "m2"
    }

    def "the two-argument ChatResponse constructor stays a success"() {
        expect:
        new GatewayController.ChatResponse("id", "text").error() == null
    }
}
