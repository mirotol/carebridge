package io.github.mirotol.carebridge.security;

import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;

import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.audit.AuditEvent;
import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.AuditTrail;
import io.github.mirotol.carebridge.audit.Refusal;

/**
 * Records logins, failed logins, logouts and refused senders in the audit trail: what happens before a controller.
 *
 * <p>If an entry cannot be added, the request goes on as if it had been, and the failure is logged. Refusing would
 * lock everybody out, and stop admissions, whenever the audit trail cannot be written, and none of these requests
 * shows patient data. Where patient data is shown, a missing entry stops the request instead.
 */
final class AccessEvents {

    private static final Logger log = LoggerFactory.getLogger(AccessEvents.class);

    private final AuditTrail audit;
    private final ObjectProvider<UserAccounts> accounts;

    /** @param accounts missing only in tests of the web layer without a database. Every name is unknown then. */
    AccessEvents(AuditTrail audit, ObjectProvider<UserAccounts> accounts) {
        this.audit = audit;
        this.accounts = accounts;
    }

    void loggedIn(Authentication authentication) {
        record(AuditRecord.of(AuditEvent.LOGIN, Actor.user(authentication.getName())));
    }

    /**
     * The name is recorded only if a user has it, disabled ones included. Anything else may be a password typed into
     * the wrong field, and the audit trail must never hold a password.
     */
    void loginFailed(String typedName) {
        Actor actor = Optional.ofNullable(typedName)
                .map(UserNames::normalize)
                .filter(UserNames::isAllowed)
                .filter(name -> Optional.ofNullable(accounts.getIfAvailable()).map(found -> found.exists(name))
                        .orElse(false))
                .map(Actor::user)
                .orElseGet(Actor::unknown);
        record(AuditRecord.of(AuditEvent.LOGIN_FAILED, actor));
    }

    /** @param authentication null if the session had already ended, which is then not recorded */
    void loggedOut(Authentication authentication) {
        if (authentication != null) {
            record(AuditRecord.of(AuditEvent.LOGOUT, Actor.user(authentication.getName())));
        }
    }

    void refused(Actor actor, Refusal refusal) {
        record(AuditRecord.refusedMessage(actor, refusal));
    }

    private void record(AuditRecord entry) {
        try {
            audit.record(entry);
        } catch (RuntimeException e) {
            // Only the kind of failure: the message of a database error can quote the values.
            log.error("Could not add {} to the audit trail ({})", entry.event(), e.getClass().getSimpleName());
        }
    }
}
