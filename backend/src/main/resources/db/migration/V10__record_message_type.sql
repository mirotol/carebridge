alter table inbound_message
    -- What kind of message this is, from its header. Empty if the header cannot be read or names a kind that
    -- CareBridge does not support, and until the message is read for the first time.
    add column type text,
    add constraint inbound_message_type_known
        check (type in ('ADMISSION', 'LAB_RESULTS'));

-- What a message writes says what it is.
update inbound_message set type = 'ADMISSION' where 'admission' = any (writes);
update inbound_message set type = 'LAB_RESULTS'
where exists (select 1 from unnest(writes) written where written like 'order %');

-- Older messages that were written have no such record. At that time, CareBridge accepted only admissions.
update inbound_message set type = 'ADMISSION' where status = 'SUCCEEDED' and writes is null;

-- A duplicate is the same as its original, byte for byte.
update inbound_message duplicate set type = original.type
from inbound_message original
where duplicate.status = 'DUPLICATE' and original.id = duplicate.duplicate_of;

-- For the others, mostly rejected ones, nobody recorded the type. It stays empty.
