package io.github.mirotol.carebridge.mapping;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;

import org.hl7.fhir.r4.model.ContactPoint;
import org.hl7.fhir.r4.model.ContactPoint.ContactPointUse;
import org.hl7.fhir.r4.model.Type;

import io.github.mirotol.carebridge.hl7.ContactDetails;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.hl7.PhoneOrEmail;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Maps PID-11, PID-13 and PID-14 to FHIR. Nothing here can stop a message: a value that cannot be used is left out,
 * with a warning that names the field and never the value.
 */
final class ContactMapper {

    private ContactMapper() {
    }

    static ContactChanges toChanges(ContactDetails details, List<MessageIssue> issues) {
        return new ContactChanges(
                each(details.addresses(), issues, (address, warnings) ->
                        Addresses.toAddress(address, ContactChanges.ADDRESSES, warnings)),
                contacts(details.homeContacts(), ContactChanges.HOME_CONTACTS, ContactPointUse.HOME, issues),
                contacts(details.workContacts(), ContactChanges.WORK_CONTACTS, ContactPointUse.WORK, issues));
    }

    private static FieldValue<List<ContactPoint>> contacts(
            FieldValue<List<PhoneOrEmail>> field, String location,
            ContactPointUse useOfField, List<MessageIssue> issues) {
        return each(field, issues, (contact, warnings) ->
                ContactPoints.toContactPoints(contact, location, useOfField, warnings));
    }

    /**
     * If the field has values but none that can be used, it counts as not sent: what we do not understand must not
     * remove what is known.
     *
     * @param mapping gives the usable values in one repetition, and adds what is wrong with it to the set
     */
    private static <S, T extends Type> FieldValue<List<T>> each(FieldValue<List<S>> field, List<MessageIssue> issues,
            BiFunction<S, Set<MessageIssue>, List<T>> mapping) {
        return switch (field) {
            case FieldValue.Absent<List<S>>() -> new FieldValue.Absent<>();
            case FieldValue.Deleted<List<S>>() -> new FieldValue.Deleted<>();
            case FieldValue.Present<List<S>>(var repetitions) -> {
                // Once for each field, however many of its values have the same problem.
                var warnings = new LinkedHashSet<MessageIssue>();
                var values = new ArrayList<T>();
                for (S repetition : repetitions) {
                    for (T value : mapping.apply(repetition, warnings)) {
                        if (values.stream().noneMatch(value::equalsDeep)) {
                            values.add(value);
                        }
                    }
                }
                issues.addAll(warnings);
                yield values.isEmpty() ? new FieldValue.Absent<>() : new FieldValue.Present<>(List.copyOf(values));
            }
        };
    }
}
