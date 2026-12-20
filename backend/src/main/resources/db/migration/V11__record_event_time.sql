alter table inbound_message
    -- When the sender recorded what the message reports, by its own clock. A range, because the time may be given
    -- only to the minute or to the day. Empty if it is missing or cannot be trusted, and if messages of this kind
    -- have none. The order of arrival then decides which message is newer.
    add column recorded_at tstzrange;
