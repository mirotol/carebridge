package io.github.mirotol.carebridge.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import io.github.mirotol.carebridge.ingestion.MllpReader.Frame;

class MllpReaderTest {

    private static final int MAX = MessageIntake.MAX_MESSAGE_BYTES;

    @Test
    void readsAMessage() throws IOException {
        assertThat(contents(frame("MSH|1\rPID|1\r"))).containsExactly("MSH|1\rPID|1\r");
    }

    @Test
    void readsAMessageThatArrivesByteByByte() throws IOException {
        byte[] sent = frame("MSH|1\r");
        byte[][] pieces = new byte[sent.length][];
        for (int i = 0; i < sent.length; i++) {
            pieces[i] = new byte[] {sent[i]};
        }

        assertThat(contents(pieces)).containsExactly("MSH|1\r");
    }

    @Test
    void readsTwoMessagesThatArriveTogether() throws IOException {
        assertThat(contents(join(frame("first"), frame("second")))).containsExactly("first", "second");
    }

    @Test
    void readsAMessageWhoseBeginningCameWithTheOneBefore() throws IOException {
        byte[] both = join(frame("first"), frame("second"));

        assertThat(contents(Arrays.copyOfRange(both, 0, 11), Arrays.copyOfRange(both, 11, both.length)))
                .containsExactly("first", "second");
    }

    /** Every byte that can be in a message. 0xFF must not be taken for the end of the stream. */
    @Test
    void changesNoByte() throws IOException {
        var all = new ByteArrayOutputStream();
        for (int b = 0; b < 256; b++) {
            if (b != MllpReader.START) {
                all.write(b);
            }
        }

        assertThat(reader(frame(all.toByteArray())).next().orElseThrow().content()).isEqualTo(all.toByteArray());
    }

    @Test
    void endsAMessageOnlyWhereBothEndBytesAre() throws IOException {
        assertThat(contents(frame("a\u001Cb\rc"), frame("d\u001C"))).containsExactly("a\u001Cb\rc", "d\u001C");
    }

    @Test
    void ignoresWhatIsOutsideAMessage() throws IOException {
        assertThat(contents(bytes("junk"), frame("first"), bytes("\r\n"), frame("second"), bytes("more junk")))
                .containsExactly("first", "second");
    }

    @Test
    void readsAnEmptyMessage() throws IOException {
        assertThat(contents(frame(""), frame("next"))).containsExactly("", "next");
    }

    @Test
    void dropsAMessageThatWasCutOff() throws IOException {
        byte[] whole = frame("MSH|1\r");

        assertThat(contents(frame("first"), Arrays.copyOf(whole, whole.length - 1))).containsExactly("first");
        assertThat(contents(Arrays.copyOf(whole, whole.length - 2))).isEmpty();
    }

    /** Otherwise the first patient's data would end up in the second patient's message. */
    @Test
    void doesNotJoinACutOffMessageWithTheNextOne() throws IOException {
        assertThat(contents(bytes("\u000BPID|first"), frame("PID|second"))).containsExactly("PID|second");
    }

    @Test
    void acceptsAMessageOfExactlyTheMaximumSize() throws IOException {
        Frame frame = reader(frame(new byte[MAX])).next().orElseThrow();

        assertThat(frame.tooLarge()).isFalse();
        assertThat(frame.content()).hasSize(MAX);
    }

    @Test
    void keepsOnlyTheBeginningOfALargerMessageAndFindsTheNextOne() throws IOException {
        MllpReader reader = reader(frame(new byte[MAX * 3]), frame("next"));

        Frame tooLarge = reader.next().orElseThrow();
        assertThat(tooLarge.tooLarge()).isTrue();
        assertThat(tooLarge.content()).hasSize(MAX);

        Frame next = reader.next().orElseThrow();
        assertThat(next.tooLarge()).isFalse();
        assertThat(next.content()).isEqualTo(bytes("next"));
    }

    @Test
    void stopsWhenTheSenderIsSilent() throws IOException {
        var reader = new MllpReader((buffer, atMost) -> {
            throw new SocketTimeoutException();
        }, Duration.ofMinutes(1), Duration.ofMinutes(1));

        assertThat(reader.next()).isEmpty();
    }

    /** One byte at a time would never run into a limit for a single read. */
    @Test
    void limitsTheTimeForAWholeMessage() throws IOException {
        var waits = new ArrayList<Duration>();
        var reader = new MllpReader((buffer, atMost) -> {
            waits.add(atMost);
            sleep(Duration.ofMillis(5));
            buffer[0] = waits.size() == 1 ? MllpReader.START : (byte) 'x';
            return 1;
        }, Duration.ofHours(1), Duration.ofMillis(100));

        assertThat(reader.next()).isEmpty();
        assertThat(waits.getFirst()).isGreaterThan(Duration.ofMinutes(59));
        assertThat(waits.subList(1, waits.size())).isNotEmpty()
                .allSatisfy(wait -> assertThat(wait).isLessThanOrEqualTo(Duration.ofMillis(100)));
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<String> contents(byte[]... pieces) throws IOException {
        MllpReader reader = reader(pieces);
        var contents = new ArrayList<String>();
        for (Optional<Frame> frame = reader.next(); frame.isPresent(); frame = reader.next()) {
            contents.add(new String(frame.get().content(), StandardCharsets.ISO_8859_1));
        }
        return contents;
    }

    /** Each read returns at most one of the pieces, as a network does. After the last one the stream ends. */
    private static MllpReader reader(byte[]... pieces) {
        Deque<byte[]> left = new ArrayDeque<>(List.of(pieces));
        return new MllpReader((buffer, atMost) -> {
            byte[] piece = left.poll();
            if (piece == null) {
                return -1;
            }
            int read = Math.min(piece.length, buffer.length);
            System.arraycopy(piece, 0, buffer, 0, read);
            if (read < piece.length) {
                left.addFirst(Arrays.copyOfRange(piece, read, piece.length));
            }
            return read;
        }, Duration.ofMinutes(1), Duration.ofMinutes(1));
    }

    private static byte[] frame(String content) {
        return frame(bytes(content));
    }

    private static byte[] frame(byte[] content) {
        return join(new byte[] {0x0B}, content, new byte[] {0x1C, 0x0D});
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] join(byte[]... parts) {
        var joined = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            joined.writeBytes(part);
        }
        return joined.toByteArray();
    }
}
