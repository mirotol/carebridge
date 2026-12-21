-- The user name of the supervisor who let this attempt replace a known birth date (ADR 23). Null for every other
-- attempt. Only this attempt skips that check, so the approval belongs to the attempt and not to the message.
alter table processing_attempt add column birth_date_approved_by text;
