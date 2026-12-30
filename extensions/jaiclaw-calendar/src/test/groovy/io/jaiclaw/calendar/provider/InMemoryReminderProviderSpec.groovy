package io.jaiclaw.calendar.provider

class InMemoryReminderProviderSpec extends ReminderProviderContractSpec {
    @Override
    ReminderProvider createProvider() {
        new InMemoryReminderProvider()
    }
}
