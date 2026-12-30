package io.jaiclaw.reminders.dispatch;

import io.jaiclaw.calendar.provider.ReminderConflictException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;

/** Blocking helpers around the reactive ReminderProvider, with a timeout. */
final class ProviderCalls {

    private ProviderCalls() {}

    static <T> T block(Mono<T> mono, Duration timeout) {
        return mono == null ? null : mono.block(timeout);
    }

    static <T> List<T> blockList(Flux<T> flux, Duration timeout) {
        if (flux == null) return List.of();
        List<T> list = flux.collectList().block(timeout);
        return list == null ? List.of() : list;
    }

    /** True when {@code e} or any cause is a {@link ReminderConflictException}. */
    static boolean isConflict(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ReminderConflictException) return true;
            if (t.getCause() == t) break;
        }
        return false;
    }
}
