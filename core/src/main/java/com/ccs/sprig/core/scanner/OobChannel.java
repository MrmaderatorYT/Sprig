package com.ccs.sprig.core.scanner;

import java.io.IOException;
import java.util.List;

/**
 * The user's own out-of-band interaction server, as configured in Sprig's Collaborator screen.
 * The scanner never contacts a default or public callback service.
 */
public interface OobChannel {
    /** Session host, for example {@code <session>.oast.example}; payloads use {@code <marker>.<host>}. */
    String payloadHost();

    /** Interactions recorded since the previous call. Must not block for long and must be thread-safe. */
    List<Event> poll() throws IOException;

    final class Event {
        public final String protocol, remoteAddress, summary, details;
        public final long timeMillis;
        public Event(String protocol, String remoteAddress, String summary, String details, long timeMillis) {
            this.protocol = protocol == null ? "" : protocol;
            this.remoteAddress = remoteAddress == null ? "" : remoteAddress;
            this.summary = summary == null ? "" : summary;
            this.details = details == null ? "" : details;
            this.timeMillis = timeMillis;
        }
    }
}
