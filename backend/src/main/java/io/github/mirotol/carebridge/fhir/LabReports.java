package io.github.mirotol.carebridge.fhir;

import java.util.List;

/**
 * A patient's latest laboratory reports.
 *
 * @param reports newest first, with reports that do not say when the observation was made last
 * @param hasMore whether the patient has older reports that are not included
 */
public record LabReports(List<LabReport> reports, boolean hasMore) {

    public LabReports {
        reports = List.copyOf(reports);
    }
}
