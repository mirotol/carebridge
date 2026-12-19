package io.github.mirotol.carebridge.hl7;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.AMBIGUOUS_PATIENT;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.MISSING_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_AUTHORITY;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_SOURCE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNREADABLE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNSUPPORTED;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import ca.uhn.hl7v2.DefaultHapiContext;
import ca.uhn.hl7v2.HL7Exception;
import ca.uhn.hl7v2.HapiContext;
import ca.uhn.hl7v2.model.v251.datatype.CX;
import ca.uhn.hl7v2.model.v251.datatype.XPN;
import ca.uhn.hl7v2.model.v251.message.ADT_A01;
import ca.uhn.hl7v2.model.v251.segment.PID;
import ca.uhn.hl7v2.model.v251.segment.PV1;
import ca.uhn.hl7v2.parser.PipeParser;
import ca.uhn.hl7v2.validation.impl.ValidationContextFactory;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Reads ADT^A01 messages in HL7 version 2.5.1. Reports every problem it can find at once, so that a
 * sender does not have to fix and resend one field at a time.
 */
@Component
@EnableConfigurationProperties(Hl7Properties.class)
public class AdmissionParser {

    private static final String MEDICAL_RECORD_NUMBER = "MR";
    private static final String LEGAL_NAME = "L";
    private static final PersonName NO_NAME = new PersonName(null, null, null, null, null);

    /** HL7 v2 writes an explicitly deleted value as two quotes, which is not the same as no value. */
    private static final String DELETED = "\"\"";

    /** HL7 allows at most 199 characters in the versions with the longest limit. */
    private static final Pattern USABLE_CONTROL_ID = Pattern.compile("[\\x20-\\x7E]{1,199}");

    /** Values of MSH-18. UTF-8 is a safe default, because HL7's own default, ASCII, is a subset of it. */
    private static final Map<String, Charset> CHARACTER_SETS = Map.of(
            "", StandardCharsets.UTF_8,
            "ASCII", StandardCharsets.US_ASCII,
            "UNICODE UTF-8", StandardCharsets.UTF_8,
            "8859/1", StandardCharsets.ISO_8859_1);

    private final Hl7Properties properties;

    /**
     * The library's validation is off for two reasons. It rejects a whole message for a bad value in a
     * field we never read, and its error texts quote the value, which is patient data.
     */
    private final HapiContext hapi = new DefaultHapiContext(ValidationContextFactory.noValidation());

    AdmissionParser(Hl7Properties properties) {
        this.properties = properties;
    }

    public ParsedMessage parse(byte[] payload) {
        var issues = new ArrayList<MessageIssue>();
        var header = MessageHeader.read(payload).orElse(null);
        if (header == null) {
            issues.add(MessageIssue.error(UNREADABLE, "MSH", "The message does not start with an MSH segment"));
            return new ParsedMessage(null, null, null, issues);
        }

        var source = properties.findSource(header.sendingApplication(), header.sendingFacility()).orElse(null);
        String sourceName = source == null ? null : source.getKey();
        String controlId = readControlId(header, issues);
        if (source == null) {
            issues.add(MessageIssue.error(UNKNOWN_SOURCE, "MSH-3",
                    "The sending application (MSH-3) and facility (MSH-4) are not a configured source"));
        }

        String text = readText(payload, header, issues);
        Admission admission = null;
        if (text != null && source != null) {
            admission = readAdmission(text, source.getValue(), issues);
        }
        return new ParsedMessage(sourceName, controlId, issues.isEmpty() ? admission : null, issues);
    }

    private static String readControlId(MessageHeader header, List<MessageIssue> issues) {
        if (header.controlId().isEmpty() || header.controlId().equals(DELETED)) {
            issues.add(MessageIssue.error(MISSING_VALUE, "MSH-10", "The message control ID is missing"));
            return null;
        }
        if (!USABLE_CONTROL_ID.matcher(header.controlId()).matches()) {
            issues.add(MessageIssue.error(INVALID_VALUE, "MSH-10",
                    "The message control ID must be 1 to 199 printable ASCII characters"));
            return null;
        }
        return header.controlId();
    }

    /** Returns the decoded message, or null if it is not one that we can read. */
    private static String readText(byte[] payload, MessageHeader header, List<MessageIssue> issues) {
        int before = issues.size();
        if (!header.messageType().equals("ADT") || !header.triggerEvent().equals("A01")) {
            issues.add(MessageIssue.error(UNSUPPORTED, "MSH-9", "Only ADT^A01 messages are supported"));
        }
        if (!header.version().equals("2.5.1")) {
            issues.add(MessageIssue.error(UNSUPPORTED, "MSH-12", "Only HL7 version 2.5.1 is supported"));
        }
        for (byte b : payload) {
            if (b == '\n') {
                issues.add(MessageIssue.error(UNREADABLE, "MSH",
                        "Segments must end with a carriage return only, but the message contains line feeds"));
                break;
            }
        }
        Charset characterSet = CHARACTER_SETS.get(header.characterSet());
        if (characterSet == null) {
            issues.add(MessageIssue.error(UNSUPPORTED, "MSH-18",
                    "The character set must be empty, ASCII, UNICODE UTF-8 or 8859/1"));
            return null;
        }
        try {
            // A new decoder fails on invalid bytes, where new String(...) would replace them silently.
            String text = characterSet.newDecoder().decode(ByteBuffer.wrap(payload)).toString();
            return issues.size() == before ? text : null;
        } catch (CharacterCodingException e) {
            issues.add(MessageIssue.error(UNREADABLE, "MSH-18",
                    "The message contains bytes that are not valid in its character set"));
            return null;
        }
    }

    private Admission readAdmission(String text, Hl7Properties.Source source, List<MessageIssue> issues) {
        try {
            if (!(new PipeParser(hapi).parse(text) instanceof ADT_A01 message)) {
                issues.add(MessageIssue.error(UNSUPPORTED, "MSH-9", "The message structure must be ADT_A01"));
                return null;
            }
            // The library accepts a message without these segments, so their absence is checked here.
            PID patient = message.getPID();
            AssignedIdentifier recordNumber = null;
            if (patient.isEmpty()) {
                issues.add(MessageIssue.error(MISSING_VALUE, "PID", "The patient segment is missing"));
            } else {
                recordNumber = readMedicalRecordNumber(patient, source, issues);
            }
            PV1 visit = message.getPV1();
            if (visit.isEmpty()) {
                issues.add(MessageIssue.error(MISSING_VALUE, "PV1", "The visit segment is missing"));
                return null;
            }
            return new Admission(
                    recordNumber,
                    readName(patient),
                    FieldValue.of(patient.getDateTimeOfBirth().getTime().getValue()),
                    FieldValue.of(patient.getAdministrativeSex().getValue()),
                    readVisitNumber(visit, source, issues),
                    readPatientClass(visit, issues),
                    FieldValue.of(visit.getAdmissionType().getValue()),
                    FieldValue.of(visit.getAdmitDateTime().getTime().getValue()),
                    source.timeZone());
        } catch (HL7Exception e) {
            // The exception is dropped on purpose: its text can quote the message.
            issues.add(MessageIssue.error(UNREADABLE, "MSH", "The message could not be read as HL7 v2"));
            return null;
        }
    }

    /**
     * Picks the one record number that we can trace to a known authority. Numbers from other
     * authorities are ignored, but two known ones mean we cannot tell which patient this is.
     */
    private static AssignedIdentifier readMedicalRecordNumber(
            PID pid, Hl7Properties.Source source, List<MessageIssue> issues) {
        List<CX> recordNumbers = Arrays.stream(pid.getPatientIdentifierList())
                .filter(identifier -> MEDICAL_RECORD_NUMBER.equals(value(identifier.getIdentifierTypeCode().getValue())))
                .filter(identifier -> value(identifier.getIDNumber().getValue()) != null)
                .toList();
        if (recordNumbers.isEmpty()) {
            issues.add(MessageIssue.error(MISSING_VALUE, "PID-3",
                    "There is no medical record number (an identifier of type MR)"));
            return null;
        }
        List<AssignedIdentifier> known = recordNumbers.stream()
                .filter(identifier -> systemOf(identifier, source.mrnSystems()) != null)
                .map(identifier -> assigned(identifier, source.mrnSystems()))
                .distinct()
                .toList();
        if (known.isEmpty()) {
            issues.add(MessageIssue.error(UNKNOWN_AUTHORITY, "PID-3",
                    "The medical record number has no assigning authority that is configured for this source"));
            return null;
        }
        if (known.size() > 1) {
            issues.add(MessageIssue.error(AMBIGUOUS_PATIENT, "PID-3",
                    "There are several different medical record numbers from configured authorities"));
            return null;
        }
        return known.getFirst();
    }

    /** Uses the legal name, or else one without a type. Aliases and maiden names are not read yet. */
    private static FieldValue<PersonName> readName(PID pid) {
        XPN[] names = pid.getPatientName();
        return Arrays.stream(names).filter(name -> LEGAL_NAME.equals(value(name.getNameTypeCode().getValue())))
                .findFirst()
                .or(() -> Arrays.stream(names).filter(name -> value(name.getNameTypeCode().getValue()) == null)
                        .findFirst())
                .map(AdmissionParser::toPersonName)
                .orElseGet(FieldValue.Absent::new);
    }

    private static FieldValue<PersonName> toPersonName(XPN name) {
        String family = name.getFamilyName().getSurname().getValue();
        var parts = new PersonName(
                value(family),
                value(name.getGivenName().getValue()),
                value(name.getSecondAndFurtherGivenNamesOrInitialsThereof().getValue()),
                value(name.getSuffixEgJRorIII().getValue()),
                value(name.getPrefixEgDR().getValue()));
        if (!parts.equals(NO_NAME)) {
            return new FieldValue.Present<>(parts);
        }
        return DELETED.equals(family) ? new FieldValue.Deleted<>() : new FieldValue.Absent<>();
    }

    private static AssignedIdentifier readVisitNumber(
            PV1 visit, Hl7Properties.Source source, List<MessageIssue> issues) {
        CX visitNumber = visit.getVisitNumber();
        if (value(visitNumber.getIDNumber().getValue()) == null) {
            issues.add(MessageIssue.error(MISSING_VALUE, "PV1-19", "The visit number is missing"));
            return null;
        }
        if (systemOf(visitNumber, source.visitNumberSystems()) == null) {
            issues.add(MessageIssue.error(UNKNOWN_AUTHORITY, "PV1-19",
                    "The visit number has no assigning authority that is configured for this source"));
            return null;
        }
        return assigned(visitNumber, source.visitNumberSystems());
    }

    private static String readPatientClass(PV1 visit, List<MessageIssue> issues) {
        String patientClass = value(visit.getPatientClass().getValue());
        if (patientClass == null) {
            issues.add(MessageIssue.error(MISSING_VALUE, "PV1-2", "The patient class is missing"));
        }
        return patientClass;
    }

    private static AssignedIdentifier assigned(CX identifier, Map<String, String> systems) {
        return new AssignedIdentifier(systemOf(identifier, systems), value(identifier.getIDNumber().getValue()));
    }

    private static String systemOf(CX identifier, Map<String, String> systems) {
        String authority = value(identifier.getAssigningAuthority().getNamespaceID().getValue());
        return authority == null ? null : systems.get(authority);
    }

    /** Returns null for an absent, blank or deleted value. None of them can serve as a required value. */
    private static String value(String raw) {
        return raw == null || raw.isBlank() || raw.equals(DELETED) ? null : raw.strip();
    }
}
