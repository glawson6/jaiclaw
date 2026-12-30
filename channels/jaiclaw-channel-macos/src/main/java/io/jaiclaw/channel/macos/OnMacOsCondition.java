package io.jaiclaw.channel.macos;

import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Matches when {@code os.name} contains "Mac". */
class OnMacOsCondition extends SpringBootCondition {

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String os = System.getProperty("os.name", "");
        return MacOs.isMacOs(os)
                ? ConditionOutcome.match("os.name is " + os)
                : ConditionOutcome.noMatch("os.name is " + os + ", not macOS");
    }
}
