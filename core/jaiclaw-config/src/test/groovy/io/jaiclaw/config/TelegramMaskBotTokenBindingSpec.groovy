package io.jaiclaw.config

import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.ConfigurationPropertySource
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource
import spock.lang.Specification

class TelegramMaskBotTokenBindingSpec extends Specification {

    private static ChannelsProperties bind(Map<String, String> props) {
        // A List, not the source itself: MapConfigurationPropertySource is also an Iterable,
        // so Groovy would otherwise pick Binder(Iterable<ConfigurationPropertySource>) with it.
        List<ConfigurationPropertySource> sources = [new MapConfigurationPropertySource(props)]
        new Binder(sources)
                .bind("jaiclaw.channels", ChannelsProperties)
                .orElse(ChannelsProperties.DEFAULT)
    }

    def "mask-bot-token defaults to true when the telegram block is configured"() {
        when:
        def channels = bind([
                "jaiclaw.channels.telegram.enabled"  : "true",
                "jaiclaw.channels.telegram.bot-token": "123:abc",
        ])

        then:
        channels.telegram().maskBotToken()
    }

    def "mask-bot-token defaults to true when no channels are configured"() {
        expect:
        bind([:]).telegram().maskBotToken()
        ChannelsProperties.TelegramProperties.builder().build().maskBotToken()
    }

    def "mask-bot-token can still be turned off"() {
        when:
        def channels = bind([
                "jaiclaw.channels.telegram.enabled"       : "true",
                "jaiclaw.channels.telegram.mask-bot-token": "false",
        ])

        then:
        !channels.telegram().maskBotToken()
    }
}
