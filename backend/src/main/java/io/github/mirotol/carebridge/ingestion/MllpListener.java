package io.github.mirotol.carebridge.ingestion;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Accepts HL7 v2 messages over MLLP, which is how hospital systems usually send them.
 *
 * <p>Each connection has a thread of its own that handles one message at a time, and reads the next one only
 * after it has answered. The order of messages for a patient depends on this.
 *
 * <p>Spring starts it last and stops it first, so everything that a message needs is there.
 */
@Component
class MllpListener implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(MllpListener.class);

    /** Longer than one attempt normally takes, also if the FHIR server does not answer. */
    private static final Duration TIME_TO_FINISH = Duration.ofSeconds(20);
    private static final Duration PAUSE_AFTER_ERROR = Duration.ofSeconds(1);

    private final MllpAnswers answers;
    private final MllpProperties properties;
    /** The open connections, with the thread that serves each of them. */
    private final Set<Connection> connections = ConcurrentHashMap.newKeySet();
    /** Null if it is not running. */
    private volatile ServerSocket server;
    private Thread acceptor;

    MllpListener(MllpAnswers answers, MllpProperties properties) {
        this.answers = answers;
        this.properties = properties;
    }

    /** Fails if the port is not free. CareBridge then does not start, rather than silently miss messages. */
    @Override
    public synchronized void start() {
        if (isRunning()) {
            return;
        }
        var address = new InetSocketAddress(properties.address(), properties.port());
        try {
            var socket = new ServerSocket();
            try {
                socket.bind(address);
            } catch (IOException e) {
                socket.close();
                throw e;
            }
            server = socket;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot listen for MLLP on " + address + ": " + e.getMessage(), e);
        }
        acceptor = startThread("mllp-acceptor", () -> acceptConnections(server));
        log.info("Listening for HL7 messages over MLLP on {}:{}", properties.address().getHostAddress(), port());
    }

    /** Lets every connection finish and answer the message that it is working on, but not begin another one. */
    @Override
    public synchronized void stop() {
        if (!isRunning()) {
            return;
        }
        closeQuietly(server);
        long deadline = System.nanoTime() + TIME_TO_FINISH.toNanos();
        try {
            acceptor.interrupt();
            acceptor.join();
            connections.forEach(Connection::stopReading);
            for (Connection connection : connections) {
                connection.thread.join(Duration.ofNanos(Math.max(0, deadline - System.nanoTime())));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!connections.isEmpty()) {
            // Nothing is lost. The messages are stored, and the senders get no answer, so they ask again.
            log.warn("Closing {} MLLP connections that are still busy", connections.size());
            connections.forEach(connection -> closeQuietly(connection.socket));
        }
        server = null;
    }

    @Override
    public boolean isRunning() {
        return server != null;
    }

    private boolean isStopping() {
        ServerSocket current = server;
        return current == null || current.isClosed();
    }

    /** The port in use, which matters if any free one was asked for. */
    int port() {
        return server.getLocalPort();
    }

    private void acceptConnections(ServerSocket server) {
        while (!server.isClosed()) {
            try {
                admit(server.accept());
            } catch (IOException e) {
                if (!server.isClosed()) {
                    // For example too many open files. It may pass, so the listener goes on.
                    log.error("Could not accept an MLLP connection: {}", e.getMessage());
                    pause();
                }
            }
        }
    }

    private void admit(Socket socket) {
        if (connections.size() >= properties.maxConnections()) {
            // Better than to leave it open without an answer: the sender notices at once that something is wrong.
            log.warn("Closed a new MLLP connection, because there are already {}", connections.size());
            closeQuietly(socket);
            return;
        }
        var connection = new Connection(socket);
        connections.add(connection);
        connection.thread.start();
    }

    private static void pause() {
        try {
            Thread.sleep(PAUSE_AFTER_ERROR);
        } catch (InterruptedException e) {
            // The listener is being stopped, which the caller notices by itself.
        }
    }

    private final class Connection {

        private final Socket socket;
        private final Thread thread;

        private Connection(Socket socket) {
            this.socket = socket;
            this.thread = newThread("mllp-" + socket.getPort(), this::serve);
        }

        private void serve() {
            try (socket) {
                // Lets the system find out about senders that are gone without having closed the connection.
                socket.setKeepAlive(true);
                InputStream in = socket.getInputStream();
                OutputStream out = socket.getOutputStream();
                var reader = new MllpReader((buffer, atMost) -> {
                    // 0 would mean to wait forever.
                    socket.setSoTimeout(Math.clamp(atMost.toMillis(), 1, Integer.MAX_VALUE));
                    return in.read(buffer);
                }, properties.idleTimeout(), properties.messageTimeout());
                for (Optional<MllpReader.Frame> frame = reader.next(); frame.isPresent() && !isStopping();
                        frame = reader.next()) {
                    out.write(framed(answers.answer(frame.get())));
                }
            } catch (IOException e) {
                // If only the answer was lost, the sender repeats the message and gets the same outcome.
                log.info("An MLLP connection was lost: {}", e.getMessage());
            } catch (RuntimeException e) {
                // A mistake in CareBridge. The text is left out, because it can quote a message.
                log.error("Closed an MLLP connection because of {}", e.getClass().getName());
            } finally {
                connections.remove(this);
            }
        }

        /** Wakes the thread if it waits for a message. It can still send the answer it is working on. */
        private void stopReading() {
            try {
                socket.shutdownInput();
            } catch (IOException e) {
                // It is closed already.
            }
        }
    }

    /** In one piece, so that it also leaves in one piece. */
    private static byte[] framed(byte[] message) {
        var frame = new ByteArrayOutputStream(message.length + 3);
        frame.write(MllpReader.START);
        frame.writeBytes(message);
        frame.write(MllpReader.END);
        frame.write(MllpReader.CARRIAGE_RETURN);
        return frame.toByteArray();
    }

    private static Thread startThread(String name, Runnable task) {
        Thread thread = newThread(name, task);
        thread.start();
        return thread;
    }

    private static Thread newThread(String name, Runnable task) {
        return Thread.ofPlatform().name(name).daemon().unstarted(task);
    }

    private static void closeQuietly(AutoCloseable socket) {
        try {
            socket.close();
        } catch (Exception e) {
            log.debug("Could not close a socket: {}", e.getMessage());
        }
    }
}
