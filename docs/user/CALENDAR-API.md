# Calendar API

*Since 2.0.0.* Module: `jaiclaw-calendar-api`.

`jaiclaw-calendar-api` holds the calendar **model** and the two provider **SPIs**. It has no
service, storage or tools. Code that only reads or writes calendar data, such as
[reminders](REMINDERS.md) or a REST client of a calendar server, can depend on it without
pulling in the calendar service.

```xml
<dependency>
    <groupId>io.jaiclaw</groupId>
    <artifactId>jaiclaw-calendar-api</artifactId>
</dependency>
```

`jaiclaw-calendar` depends on it and implements both SPIs, in memory and on Redis.

## Moved from `jaiclaw-calendar`

The model classes used to live in `jaiclaw-calendar`. Their packages are unchanged
(`io.jaiclaw.calendar.model`, `io.jaiclaw.calendar.provider`), and `jaiclaw-calendar` still
brings them in transitively. Only code that depends on the model without the service needs
the new artifact.

## Model (`io.jaiclaw.calendar.model`)

| Type | What it is |
|---|---|
| `CalendarEvent` | an event or a task. `kind` is `EVENT` or `TASK`; a task has `completedAt` when done. Events stored before 2.0.0 deserialize as `EVENT` |
| `EventKind` | `EVENT`, `TASK` |
| `Reminder` | a reminder for an event or a standalone one: `fireAt` or `offsetMinutes` before the event, `channels`, `status`, `snoozedUntil`, `sentAt`, `ackedAt`, optional `recurrenceRule` (RRULE) and `metadata` |
| `ReminderStatus` | `PENDING` → `SENT` → `ACKED`; also `SNOOZED` and `CANCELLED` |
| `ReminderOffset` | an offset before an event's start |
| `CalendarInfo`, `Attendee`, `AttendeeStatus`, `EventStatus`, `TimeSlot`, `AppointmentRequest` | calendars, attendees, free slots, booking requests |

`io.jaiclaw.calendar.recurrence.RecurrenceRule` supports a subset of RFC 5545 RRULE: `FREQ` (daily, weekly, monthly, yearly), `INTERVAL`, plain-weekday `BYDAY` with `FREQ=WEEKLY`, `COUNT` and `UNTIL`.

## SPIs (`io.jaiclaw.calendar.provider`)

Both SPIs are reactive (`Mono` / `Flux`) and tenant-scoped: methods take the tenant id, or read it from the record they store (`CalendarEvent.tenantId`, `Reminder.tenantId`).

**`CalendarProvider`:** `createEvent`, `getEvent`, `listEvents`, `updateEvent`,
`deleteEvent`, `listCalendars`, `createCalendar`, `getAvailableSlots`,
`scheduleAppointment`, and task helpers (complete a task, list open tasks).

**`ReminderProvider`:**

| Method | Contract |
|---|---|
| `createReminder`, `getReminder`, `listReminders`, `updateReminder`, `deleteReminder` | CRUD |
| `listDueReminders(tenant, asOf, lookback, limit)` | `PENDING` reminders, and `SNOOZED` ones whose snooze ended, due in `[asOf - lookback, asOf]` |
| `markSent(tenant, id, at, channels)` | the **claim**: atomic. A second claim fails with `ReminderConflictException`. A recurring reminder moves to its next occurrence |
| `acknowledge`, `snooze` | user actions |
| `rescheduleForEvent`, `cancelForEvent` | keep event reminders in step when the event moves or is deleted |

`ReminderTransitions` holds the allowed status transitions, so every implementation enforces
the same rules. An implementation shared by several replicas must make `markSent` atomic
across them; the Redis provider does this with a claim. Otherwise, reminders are sent twice.

## Writing a provider

Implement `ReminderProvider` (and `CalendarProvider` if you need events) and expose it as a
bean. `jaiclaw-calendar` and `jaiclaw-reminders` both back off when you define your own
(`@ConditionalOnMissingBean`). The in-memory and Redis providers in `jaiclaw-calendar` are
the reference implementations. Their specs cover the claim, recurrence and transition rules.
