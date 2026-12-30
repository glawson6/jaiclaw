package io.jaiclaw.agent

import io.jaiclaw.config.ErrorMessages
import org.springframework.ai.retry.NonTransientAiException
import org.springframework.ai.retry.TransientAiException
import org.springframework.web.client.HttpClientErrorException
import org.springframework.http.HttpStatus
import spock.lang.Specification

class AgentFailureKindSpec extends Specification {

    def "provider failures are recognised by type, anywhere in the cause chain"() {
        expect:
        AgentFailureKind.classify(failure) == AgentFailureKind.PROVIDER

        where:
        failure << [
                new NonTransientAiException("401 invalid x-api-key"),
                new TransientAiException("429 rate limited"),
                new RuntimeException("wrapped", new NonTransientAiException("401")),
                new IllegalStateException("outer", new RuntimeException("mid", new TransientAiException("503"))),
                HttpClientErrorException.create(HttpStatus.UNAUTHORIZED, "Unauthorized", null, null, null),
        ]
    }

    def "anything else is a general failure, whatever its message says"() {
        expect:
        AgentFailureKind.classify(failure) == AgentFailureKind.GENERAL

        where:
        failure << [
                new IllegalStateException("provider returned 401"),   // text never decides
                new NullPointerException(),
                new RuntimeException("x", new IllegalArgumentException("y")),
                null,
        ]
    }

    def "a cause cycle does not loop"() {
        given:
        RuntimeException a = new RuntimeException("a")
        RuntimeException b = new RuntimeException("b", a)
        a.initCause(b)

        expect:
        AgentFailureKind.classify(a) == AgentFailureKind.GENERAL
    }

    def "the user message comes from ErrorMessages, falling back to the defaults"() {
        given:
        ErrorMessages custom = ErrorMessages.builder()
                .providerError("The assistant is unavailable right now.")
                .generalError("Something went wrong.")
                .build()

        expect:
        AgentFailureKind.PROVIDER.userMessage(custom) == "The assistant is unavailable right now."
        AgentFailureKind.GENERAL.userMessage(custom) == "Something went wrong."
        AgentFailureKind.PROVIDER.userMessage(null) == ErrorMessages.DEFAULT.providerError()
        AgentFailureKind.GENERAL.userMessage(ErrorMessages.builder().build()) == ErrorMessages.DEFAULT.generalError()
        AgentFailureKind.PROVIDER.wireValue() == "provider"
        AgentFailureKind.GENERAL.wireValue() == "general"
    }
}
