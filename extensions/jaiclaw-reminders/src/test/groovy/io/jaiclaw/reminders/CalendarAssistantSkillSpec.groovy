package io.jaiclaw.reminders

import io.jaiclaw.skills.SkillLoader
import spock.lang.Specification

import java.nio.file.Path

class CalendarAssistantSkillSpec extends Specification {

    def "the bundled calendar-assistant skill loads and passes the security scan"() {
        when:
        def skills = new SkillLoader().loadFromDirectory(Path.of("src/main/resources/skills"))
        def skill = skills.find { it.name() == "calendar-assistant" }

        then:
        skill != null
        skill.description().contains("remind me to X at T")
        ["complete_task", "ack_reminder", "snooze_reminder", "update_event", "time_lookup", "[r:"].every {
            skill.content().contains(it)
        }
    }
}
