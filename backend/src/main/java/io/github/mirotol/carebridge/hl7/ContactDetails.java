package io.github.mirotol.carebridge.hl7;

import java.util.List;

/**
 * Where a patient can be reached, as sent. Each field can hold several values, and speaks about all of its own at once.
 *
 * @param addresses      PID-11
 * @param homeContacts   PID-13, which is also where personal mobile numbers and email addresses are
 * @param workContacts   PID-14
 */
public record ContactDetails(
        FieldValue<List<PostalAddress>> addresses,
        FieldValue<List<PhoneOrEmail>> homeContacts,
        FieldValue<List<PhoneOrEmail>> workContacts) {

    /** For a message that has none of the three fields. */
    public static final ContactDetails NOT_MENTIONED =
            new ContactDetails(new FieldValue.Absent<>(), new FieldValue.Absent<>(), new FieldValue.Absent<>());
}
