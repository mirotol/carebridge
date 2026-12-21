package io.github.mirotol.carebridge.audit;

/**
 * The audit trail. There is no way to change or remove an entry, here or in the database (migration V15).
 *
 * <p>{@link #record} throws if the entry could not be added. Whoever shows patient data must then show nothing,
 * so that nobody sees data without a record of it.
 */
public interface AuditTrail {

    /** @throws AuditUnavailableException if the entry could not be added */
    void record(AuditRecord entry);

    AuditPage findPage(AuditQuery query);

    /** @throws IllegalArgumentException if the text does not come from {@link AuditPage#nextCursor()} */
    static long parseCursor(String text) {
        try {
            long id = Long.parseLong(text);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException e) {
            // Below.
        }
        throw new IllegalArgumentException("Not a cursor");
    }
}
