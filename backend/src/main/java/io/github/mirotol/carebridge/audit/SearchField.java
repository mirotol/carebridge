package io.github.mirotol.carebridge.audit;

/** What a patient search looked at. The value that was searched for is never recorded. */
public enum SearchField {
    FAMILY_NAME("family name"),
    RECORD_NUMBER("record number");

    private final String words;

    SearchField(String words) {
        this.words = words;
    }

    String words() {
        return words;
    }
}
