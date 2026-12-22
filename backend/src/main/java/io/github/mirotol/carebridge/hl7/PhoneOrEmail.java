package io.github.mirotol.carebridge.hl7;

/**
 * One phone number or email address from PID-13 or PID-14, as sent. Any part may be null.
 *
 * @param number            XTN-1, the whole number as one text. HL7 keeps it only for old systems
 * @param use               XTN-2, such as "PRN" for a residence
 * @param equipment         XTN-3, such as "CP" for a mobile phone
 * @param email             XTN-4
 * @param countryCode       XTN-5
 * @param areaCode          XTN-6
 * @param localNumber       XTN-7
 * @param extension         XTN-8
 * @param unformattedNumber XTN-12, a number that the sender could not take apart
 * @param cut               whether the library has dropped a part, see {@link Repetitions#isCut}
 */
public record PhoneOrEmail(
        String number,
        String use,
        String equipment,
        String email,
        String countryCode,
        String areaCode,
        String localNumber,
        String extension,
        String unformattedNumber,
        boolean cut) {
}
