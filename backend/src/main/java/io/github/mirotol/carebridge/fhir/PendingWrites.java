package io.github.mirotol.carebridge.fhir;

import java.util.ArrayList;
import java.util.List;

import org.hl7.fhir.r4.model.Bundle;

import io.github.mirotol.carebridge.messaging.MessageIssue;

/** What one message is about to write, in one transaction, and what somebody should know about it. */
final class PendingWrites {

    private final Bundle transaction = new Bundle().setType(Bundle.BundleType.TRANSACTION);
    private final List<MessageIssue> warnings = new ArrayList<>();

    Bundle transaction() {
        return transaction;
    }

    void warn(MessageIssue warning) {
        warnings.add(warning);
    }

    /** They count only if the transaction is sent. */
    List<MessageIssue> warnings() {
        return List.copyOf(warnings);
    }
}
