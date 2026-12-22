package io.github.mirotol.carebridge.hl7;

import java.util.Optional;

import io.github.mirotol.carebridge.messaging.MessageType;

/** Recognizes the kinds of message that CareBridge can read, as MSH-9 names them. */
public final class MessageTypes {

    private MessageTypes() {
    }

    /**
     * Finds the kind of message from the header alone, so it also works if the rest cannot be read.
     * Returns nothing for a kind that is not supported.
     */
    public static Optional<MessageType> of(byte[] payload) {
        return MessageHeader.read(payload).flatMap(MessageTypes::of);
    }

    static Optional<MessageType> of(MessageHeader header) {
        return Optional.ofNullable(switch (header.messageType() + "^" + header.triggerEvent()) {
            case "ADT^A01" -> MessageType.ADMISSION;
            case "ADT^A03" -> MessageType.DISCHARGE;
            case "ADT^A08" -> MessageType.PATIENT_UPDATE;
            case "ADT^A11" -> MessageType.ADMISSION_CANCELLED;
            case "ADT^A13" -> MessageType.DISCHARGE_CANCELLED;
            case "ADT^A40" -> MessageType.PATIENT_MERGE;
            case "ORU^R01" -> MessageType.LAB_RESULTS;
            default -> null;
        });
    }

    /** Whether any message of this type (MSH-9.1) is supported, whatever its event. */
    static boolean isKnownType(String messageType) {
        return messageType.equals("ADT") || messageType.equals("ORU");
    }
}
