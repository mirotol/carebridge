package io.github.mirotol.carebridge.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Uses real connections. The answers are made up, so nothing here depends on HL7. */
@Timeout(30)
class MllpListenerTest {

    /** A stand-in that answers "x" with "ok x", and can be told to wait or to fail. */
    private static final class Answers extends MllpAnswers {

        private final List<String> received = new CopyOnWriteArrayList<>();
        private final CountDownLatch slowStarted = new CountDownLatch(1);
        private final CountDownLatch slowMayFinish = new CountDownLatch(1);

        private Answers() {
            super(null);
        }

        @Override
        byte[] answer(MllpReader.Frame frame) {
            String message = new String(frame.content(), StandardCharsets.US_ASCII);
            received.add(message);
            if (message.equals("slow")) {
                slowStarted.countDown();
                await(slowMayFinish);
            }
            if (message.equals("broken")) {
                throw new IllegalStateException();
            }
            return bytes("ok " + message);
        }
    }

    private final Answers answers = new Answers();
    private MllpListener listener;

    @AfterEach
    void stop() {
        answers.slowMayFinish.countDown();
        if (listener != null) {
            listener.stop();
        }
    }

    @Test
    void answersSeveralMessagesOnOneConnection() throws IOException {
        start(10, Duration.ofMinutes(1));
        try (Socket sender = connect()) {
            send(sender, "first");
            assertThat(answerTo(sender)).isEqualTo("ok first");
            send(sender, "second");
            assertThat(answerTo(sender)).isEqualTo("ok second");
        }
    }

    /** Also if the sender does not wait for the answer, as it should. */
    @Test
    void beginsAMessageOnlyWhenTheOneBeforeHasBeenAnswered() throws Exception {
        start(10, Duration.ofMinutes(1));
        try (Socket sender = connect()) {
            send(sender, "slow");
            send(sender, "next");
            await(answers.slowStarted);
            Thread.sleep(200);
            assertThat(answers.received).containsExactly("slow");

            answers.slowMayFinish.countDown();
            assertThat(answerTo(sender)).isEqualTo("ok slow");
            assertThat(answerTo(sender)).isEqualTo("ok next");
        }
    }

    @Test
    void servesOtherConnectionsWhileOneIsBusy() throws IOException {
        start(10, Duration.ofMinutes(1));
        try (Socket busy = connect(); Socket other = connect()) {
            send(busy, "slow");
            await(answers.slowStarted);

            send(other, "other");
            assertThat(answerTo(other)).isEqualTo("ok other");
        }
    }

    @Test
    void survivesConnectionsThatGoWrong() throws IOException {
        start(10, Duration.ofMinutes(1));
        try (Socket broken = connect()) {
            send(broken, "broken");
            assertThat(broken.getInputStream().read()).as("closed").isEqualTo(-1);
        }
        try (Socket gone = connect()) {
            gone.getOutputStream().write(bytes("\u000Bhalf a mess"));
            gone.setSoLinger(true, 0); // Ends the connection with a reset instead of a proper close.
        }
        try (Socket next = connect()) {
            send(next, "next");
            assertThat(answerTo(next)).isEqualTo("ok next");
        }
        assertThat(answers.received).containsExactly("broken", "next");
    }

    @Test
    void limitsTheNumberOfConnections() throws Exception {
        start(1, Duration.ofMinutes(1));
        try (Socket first = connect()) {
            send(first, "first");
            assertThat(answerTo(first)).isEqualTo("ok first");

            try (Socket second = connect()) {
                assertThat(second.getInputStream().read()).as("closed").isEqualTo(-1);
            }
        }
        // The place is free again as soon as the listener has noticed that the first one is gone.
        String answer = null;
        while (answer == null) {
            try (Socket third = connect()) {
                send(third, "third");
                answer = answerTo(third);
            } catch (SocketException e) {
                Thread.sleep(20);
            }
        }
        assertThat(answer).isEqualTo("ok third");
    }

    @Test
    void closesAConnectionThatIsSilentForTooLong() throws IOException {
        start(10, Duration.ofMillis(200));
        try (Socket sender = connect()) {
            assertThat(sender.getInputStream().read()).isEqualTo(-1);
        }
    }

    @Test
    void finishesAndAnswersTheCurrentMessageBeforeItStops() throws Exception {
        start(10, Duration.ofMinutes(1));
        int port = listener.port();
        try (Socket idle = connect(); Socket busy = connect()) {
            send(busy, "slow");
            send(busy, "too late");
            await(answers.slowStarted);

            CompletableFuture<Void> stopped = CompletableFuture.runAsync(listener::stop);
            assertThat(idle.getInputStream().read()).as("closed at once").isEqualTo(-1);
            assertThat(stopped).isNotDone();

            answers.slowMayFinish.countDown();
            assertThat(answerTo(busy)).isEqualTo("ok slow");
            stopped.get(10, TimeUnit.SECONDS);
        }
        assertThat(answers.received).containsExactly("slow");
        assertThat(listener.isRunning()).isFalse();
        assertThatThrownBy(() -> new Socket(InetAddress.getLoopbackAddress(), port).close())
                .isInstanceOf(IOException.class);
    }

    @Test
    void canBeStartedAgain() throws IOException {
        start(10, Duration.ofMinutes(1));
        listener.stop();
        listener.start();

        try (Socket sender = connect()) {
            send(sender, "again");
            assertThat(answerTo(sender)).isEqualTo("ok again");
        }
    }

    @Test
    void refusesToStartIfThePortIsTaken() {
        start(10, Duration.ofMinutes(1));
        var second = new MllpListener(answers, properties(listener.port(), 10, Duration.ofMinutes(1)));

        assertThatThrownBy(second::start).isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining(Integer.toString(listener.port()));
        assertThat(second.isRunning()).isFalse();
    }

    private void start(int maxConnections, Duration idleTimeout) {
        listener = new MllpListener(answers, properties(0, maxConnections, idleTimeout));
        listener.start();
    }

    private static MllpProperties properties(int port, int maxConnections, Duration idleTimeout) {
        return new MllpProperties(
                InetAddress.getLoopbackAddress(), port, maxConnections, idleTimeout, Duration.ofSeconds(10));
    }

    private Socket connect() throws IOException {
        var socket = new Socket(InetAddress.getLoopbackAddress(), listener.port());
        socket.setSoTimeout(10_000);
        return socket;
    }

    private static void send(Socket socket, String message) throws IOException {
        socket.getOutputStream().write(bytes("\u000B" + message + "\u001C\r"));
    }

    /** Fails with a {@link SocketException} if the connection is closed instead. */
    private static String answerTo(Socket socket) throws IOException {
        byte[] answer = new byte[100];
        int length = 0;
        while (length < 2 || answer[length - 2] != 0x1C) {
            int b = socket.getInputStream().read();
            if (b == -1) {
                throw new SocketException("Closed");
            }
            answer[length++] = (byte) b;
        }
        assertThat(answer[0]).isEqualTo((byte) 0x0B);
        assertThat(answer[length - 1]).isEqualTo((byte) '\r');
        return new String(Arrays.copyOfRange(answer, 1, length - 2), StandardCharsets.US_ASCII);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }
}
