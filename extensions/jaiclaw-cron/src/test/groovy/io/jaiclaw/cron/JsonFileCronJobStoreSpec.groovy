package io.jaiclaw.cron

import io.jaiclaw.core.model.CronJob
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

class JsonFileCronJobStoreSpec extends Specification {

    @TempDir
    Path tempDir

    def "one-shot fields survive a save/load round trip"() {
        given:
        def file = tempDir.resolve("jobs.json")
        def runAt = Instant.parse("2026-12-24T09:00:00Z")
        new JsonFileCronJobStore(file).save(CronJob.builder().id("r1").name("Reminder")
                .prompt("Buy gifts").runAt(runAt).removeOnComplete(true)
                .deliveryChannel("telegram").deliveryTarget("42").enabled(true).build())

        when:
        def loaded = new JsonFileCronJobStore(file).get("r1").get()

        then:
        loaded.runAt() == runAt
        loaded.removeOnComplete()
        loaded.oneShot()
        loaded.schedule() == null
        loaded.deliveryTarget() == "42"

        and: "the derived oneShot() helper is not written as a property"
        !Files.readString(file).contains("oneShot")
    }

    def "a jobs file written before the one-shot fields existed still loads"() {
        given:
        def file = tempDir.resolve("legacy.json")
        Files.writeString(file, '''[{"id":"old","name":"Old","agentId":"default","schedule":"0 9 * * *",
            "timezone":"UTC","prompt":"hi","deliveryChannel":null,"deliveryTarget":null,"enabled":true,
            "lastRunAt":null,"nextRunAt":null,"tenantId":null}]''')

        when:
        def loaded = new JsonFileCronJobStore(file).get("old").get()

        then:
        loaded.schedule() == "0 9 * * *"
        loaded.runAt() == null
        !loaded.removeOnComplete()
        !loaded.oneShot()
    }
}
