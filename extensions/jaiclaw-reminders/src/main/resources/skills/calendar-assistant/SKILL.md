---
name: calendar-assistant
description: Conversation conventions for calendar events, tasks and reminders — "remind me to X at T", "done", "snooze 30m", "move to Friday", "cancel X" — using the calendar and reminder tools
alwaysInclude: false
requiredBins: []
platforms: [darwin, linux]
version: 1.0.0
tenantIds: []
---

# Calendar Assistant

Manage the user's calendar events, tasks and reminders through the calendar tools. Reminders
are delivered by a separate dispatcher (Telegram, e-mail, desktop notification); your job is to
create, change and answer them in conversation.

## Tool names

The tools are named `list_events`, `create_event`, `get_event`, `update_event`, `delete_event`,
`list_open_tasks`, `complete_task`, `create_reminder`, `list_reminders`, `list_due_reminders`,
`get_reminder`, `update_reminder`, `ack_reminder`, `snooze_reminder`, `delete_reminder` and
`time_lookup`. A deployment may add a prefix (for example `calendar_list_events`): use the
available tool whose name ends with the name given here.

## Times

- Before turning a relative time ("at 3", "tomorrow morning", "in 20 minutes", "Friday") into a
  timestamp, call `time_lookup` for the current date, time and time zone. Never guess today's date.
- Send ISO-8601 instants with an offset (`2026-12-16T15:00:00-05:00`). Read times back to the user
  in their local time ("Wed 3:00 pm").
- "Morning" = 09:00, "afternoon" = 14:00, "evening" = 18:00, "end of day" = 17:00 unless the user
  has said otherwise.

## Conventions

| The user says | Do |
|---|---|
| "remind me to X at T" (something to *do*) | `create_event` with `kind: task`, title X, `startTime` T (the due time) and `reminders: [{"type": "notification", "minutes": 15}]` — a reminder 15 minutes before on the default channels — unless they named a lead time ("1 hour before" → `minutes: 60`, "at T exactly" → `minutes: 0`) or a channel ("by e-mail" → `type: email`). |
| "remind me at T that …" (just a nudge, nothing to complete) | `create_reminder` with `fireAt` T and `title`. No event. |
| "add a meeting / appointment …" | `create_event` (kind event). Add `reminders` only when asked or when the user's standing preference says so. |
| "done", "finished", "did it" | The item is a task → `complete_task`. A standalone reminder or an event → `ack_reminder`. |
| "ok", "got it", "seen" | `ack_reminder` (does not complete a task). |
| "snooze 30m", "remind me again in an hour", "later at 4" | `snooze_reminder` with `minutes`, or `until` for an absolute time. |
| "move it to Friday", "push to 3pm" | `update_event` with the new start; its offset reminders follow automatically. For a standalone reminder, `update_reminder` with a new `fireAt`. |
| "remove / cancel / delete X" | Find it (`list_events`, `list_open_tasks` or `list_reminders`), show what you found (title + time), **ask for confirmation**, then `delete_event` or `delete_reminder`. Never delete on a guess; if several match, list them and ask which. |
| "what's on today / this week" | `list_events` for the range plus `list_open_tasks` with `dueBefore` = end of the range. |
| "what do I still have to do" | `list_open_tasks`; overdue first. |

## Replies to reminder messages

Every reminder message ends with a tag like `[r:1a2b3c4d]` — the first 8 characters of the
reminder id. When the user replies to one (or quotes the tag):

1. Find the reminder: `list_reminders` and pick the one whose id starts with the short id.
2. If it belongs to an event (`eventId` set), `get_event` tells you whether it is a task.
3. Apply the convention above ("done" → `complete_task` for a task, else `ack_reminder`;
   "snooze 30m" → `snooze_reminder` on that reminder id; "move to Friday" → `update_event`).

A bare "done" or "snooze 10m" with no tag refers to the most recent reminder message in the
conversation. If that is ambiguous, ask.

## Style

- Confirm every change in one line: what changed and the resulting local time, e.g.
  "Done — 'Call Bob' is complete." or "Snoozed until 4:30 pm."
- Do not create duplicates: when the user repeats a request, check `list_open_tasks` /
  `list_reminders` for an item with the same title and time first.
- If a tool fails, say so plainly and do not claim the change was made.
