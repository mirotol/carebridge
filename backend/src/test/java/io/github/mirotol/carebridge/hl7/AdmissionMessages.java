package io.github.mirotol.carebridge.hl7;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

/** Reads admissions for tests, with the real parser. */
public final class AdmissionMessages {

    private AdmissionMessages() {
    }

    /**
     * Reads an update for the patient with record number 12345 that says nothing else about them.
     *
     * @param address PID-11, as in a message
     * @param home    PID-13
     * @param work    PID-14
     */
    public static Admission withContacts(String address, String home, String work) {
        return read("MSH|^~\\&|ADT1|HOSP_A|CAREBRIDGE|CB|20261219083000||ADT^A08^ADT_A01|MSG1|P|2.5.1\r"
                + "EVN||20261219083000\r"
                + "PID|1||12345^^^HOSP_A^MR||Example^Ada||19700517|F|||" + address + "||" + home + "|" + work + "\r");
    }

    /**
     * Reads an update for the same patient that says nothing else about them.
     *
     * @param race      PID-10, as in a message
     * @param ethnicity PID-22
     */
    public static Admission withRaceAndEthnicity(String race, String ethnicity) {
        return read("MSH|^~\\&|ADT1|HOSP_A|CAREBRIDGE|CB|20261219083000||ADT^A08^ADT_A01|MSG1|P|2.5.1\r"
                + "EVN||20261219083000\r"
                + "PID|1||12345^^^HOSP_A^MR||Example^Ada||19700517|F||" + race + "||||||||||||" + ethnicity + "\r");
    }

    /** Reads a message that has no errors. */
    public static Admission read(String message) {
        ParsedMessage parsed = new MessageParser(LabMessages.settings()).parse(message.getBytes(StandardCharsets.UTF_8));
        assertThat(parsed.issues()).isEmpty();
        return (Admission) parsed.content();
    }
}
