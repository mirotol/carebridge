package io.github.mirotol.carebridge.hl7;

/**
 * One address from PID-11, as sent. Any part may be null.
 *
 * @param streetAddress    XAD-1.1, the first line
 * @param streetName       XAD-1.2
 * @param dwellingNumber   XAD-1.3
 * @param otherDesignation XAD-2, the second line
 * @param type             XAD-7, such as "H" for home
 * @param validFrom        XAD-13
 * @param validUntil       XAD-14
 * @param cut              whether the library has dropped a part, see {@link Repetitions#isCut}
 */
public record PostalAddress(
        String streetAddress,
        String streetName,
        String dwellingNumber,
        String otherDesignation,
        String city,
        String state,
        String postalCode,
        String country,
        String type,
        String validFrom,
        String validUntil,
        boolean cut) {
}
