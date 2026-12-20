package io.github.mirotol.carebridge.ingestion;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Finds the messages in the bytes of one connection. TCP delivers a stream without boundaries: a message can
 * arrive in pieces, or together with the next one. The Minimal Lower Layer Protocol (MLLP) therefore puts
 * <a href="https://www.hl7.org/documentcenter/public/wg/inm/mllp_transport_specification.PDF">0x0B before a
 * message, and 0x1C 0x0D after it</a>.
 *
 * <p>Does not decode anything, because the message itself names its character set.
 */
final class MllpReader {

    static final byte START = 0x0B;
    static final byte END = 0x1C;
    static final byte CARRIAGE_RETURN = 0x0D;

    private static final Logger log = LoggerFactory.getLogger(MllpReader.class);

    /** Where the bytes come from. */
    @FunctionalInterface
    interface Source {

        /**
         * Works like {@link java.io.InputStream#read(byte[])}.
         *
         * @throws SocketTimeoutException if nothing arrives in time
         */
        int read(byte[] buffer, Duration atMost) throws IOException;
    }

    /**
     * @param content  the bytes between the start and the end. If it is too large, only the first
     *                 {@link MessageIntake#MAX_MESSAGE_BYTES} of them
     * @param tooLarge whether there were more
     */
    record Frame(byte[] content, boolean tooLarge) {
    }

    private final Source source;
    private final Duration idleTimeout;
    private final Duration messageTimeout;

    /** May already hold the beginning of the next message, so it lives as long as the connection. */
    private final byte[] buffer = new byte[8192];
    private int position;
    private int limit;
    /** In the time of {@link System#nanoTime()}. A sender cannot extend it by sending single bytes. */
    private long deadline;

    MllpReader(Source source, Duration idleTimeout, Duration messageTimeout) {
        this.source = source;
        this.idleTimeout = idleTimeout;
        this.messageTimeout = messageTimeout;
    }

    /**
     * Waits for the next message. Returns nothing if there will not be another one: the sender has closed the
     * connection or has been silent for too long. An incomplete message is dropped. It was never acknowledged,
     * so it is still the sender's.
     */
    Optional<Frame> next() throws IOException {
        return skipToStart() ? readContent() : Optional.empty();
    }

    /** Returns whether a message begins. Bytes between two messages mean nothing in MLLP, so they are ignored. */
    private boolean skipToStart() throws IOException {
        startTimer(idleTimeout);
        long ignored = 0;
        try {
            for (int b = read(); b != -1; b = read()) {
                if (b == START) {
                    return true;
                }
                // Some senders put a line end after each message.
                ignored += b == '\r' || b == '\n' ? 0 : 1;
            }
        } catch (SocketTimeoutException e) {
            log.info("Closing an MLLP connection that has had no message for {} s", idleTimeout.toSeconds());
        } finally {
            if (ignored > 0) {
                log.warn("Ignored {} bytes outside an MLLP message", ignored);
            }
        }
        return false;
    }

    private Optional<Frame> readContent() throws IOException {
        startTimer(messageTimeout);
        var content = new ByteArrayOutputStream();
        boolean tooLarge = false;
        boolean endSeen = false;
        try {
            for (int b = read(); b != -1; b = read()) {
                if (b == START) {
                    // The sender gave up on a message and began again. Joining the two could put one patient's
                    // data into another patient's message.
                    log.warn("Dropped an incomplete message, because another one began inside it");
                    startTimer(messageTimeout);
                    content.reset();
                    tooLarge = false;
                    endSeen = false;
                    continue;
                }
                if (endSeen) {
                    if (b == CARRIAGE_RETURN) {
                        return Optional.of(new Frame(content.toByteArray(), tooLarge));
                    }
                    // It was not the end, so it belongs to the message. The parser decides what to make of it.
                    tooLarge |= !append(content, END);
                }
                endSeen = b == END;
                if (!endSeen) {
                    tooLarge |= !append(content, b);
                }
            }
            log.warn("Dropped an incomplete message, because the connection ended inside it");
        } catch (SocketTimeoutException e) {
            log.warn("Dropped an incomplete message and closing its connection: it did not arrive within {} s",
                    messageTimeout.toSeconds());
        }
        return Optional.empty();
    }

    /** Returns false if the message is full. The rest is read too, or the next message could not be found. */
    private static boolean append(ByteArrayOutputStream content, int b) {
        if (content.size() == MessageIntake.MAX_MESSAGE_BYTES) {
            return false;
        }
        content.write(b);
        return true;
    }

    private void startTimer(Duration timeout) {
        deadline = System.nanoTime() + timeout.toNanos();
    }

    /** Returns the next byte, or -1 at the end of the stream. */
    private int read() throws IOException {
        if (position == limit) {
            Duration left = Duration.ofNanos(deadline - System.nanoTime());
            if (!left.isPositive()) {
                throw new SocketTimeoutException();
            }
            position = 0;
            limit = Math.max(0, source.read(buffer, left));
            if (limit == 0) {
                return -1;
            }
        }
        // Without the sign, or 0xFF would look like the end of the stream.
        return buffer[position++] & 0xFF;
    }
}
