package io.github.mirotol.carebridge.hl7;

import java.util.Arrays;
import java.util.Optional;

/** The kinds of message that CareBridge can read, as MSH-9 names them. */
public enum MessageType {

    ADMISSION("ADT", "A01"),
    LAB_RESULTS("ORU", "R01");

    private final String messageCode;
    private final String triggerEvent;

    MessageType(String messageCode, String triggerEvent) {
        this.messageCode = messageCode;
        this.triggerEvent = triggerEvent;
    }

    /**
     * Finds the kind of message from the header alone, so it also works if the rest cannot be read.
     * Returns nothing for a kind that is not supported.
     */
    public static Optional<MessageType> of(byte[] payload) {
        return MessageHeader.read(payload).flatMap(MessageType::of);
    }

    static Optional<MessageType> of(MessageHeader header) {
        return Arrays.stream(values())
                .filter(type -> type.messageCode.equals(header.messageType())
                        && type.triggerEvent.equals(header.triggerEvent()))
                .findFirst();
    }
}
