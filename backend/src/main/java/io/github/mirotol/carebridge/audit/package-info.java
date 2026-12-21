/**
 * The audit trail: who did what in CareBridge, and when. Entries are only ever added (ADR 22). They name people,
 * senders and commands, and they point to a message or a patient by ID, but they never hold patient data, search
 * terms, passwords or tokens. Knows nothing about HL7, FHIR or Spring Security.
 */
package io.github.mirotol.carebridge.audit;
