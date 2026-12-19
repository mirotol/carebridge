package io.github.mirotol.carebridge.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MessageCursorTest {

    private static final UUID ID = UUID.fromString("3f0c1a52-7c1e-4b7a-9f0e-2d6b8a1c4e5f");

    @Test
    void survivesTheWayThroughAUrl() {
        var cursor = new MessageCursor(Instant.parse("2026-12-19T08:30:00.123456Z"), ID);

        assertThat(cursor.toString()).matches("[0-9a-f_-]+");
        assertThat(MessageCursor.parse(cursor.toString())).isEqualTo(cursor);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "abc",
            "1766133000123456",
            "_3f0c1a52-7c1e-4b7a-9f0e-2d6b8a1c4e5f",
            "-1_3f0c1a52-7c1e-4b7a-9f0e-2d6b8a1c4e5f",
            "9999999999999999999_3f0c1a52-7c1e-4b7a-9f0e-2d6b8a1c4e5f",
            "1766133000123456_3f0c1a527c1e4b7a9f0e2d6b8a1c4e5fffff",
            "1766133000123456_------------------------------------"})
    void refusesAnythingElse(String text) {
        assertThatIllegalArgumentException().isThrownBy(() -> MessageCursor.parse(text));
    }
}
