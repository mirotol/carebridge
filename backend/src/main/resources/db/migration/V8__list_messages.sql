-- For the list of messages. It is read backwards, newest first, and the ID orders messages that arrived at
-- the same moment.
create index inbound_message_newest on inbound_message (received_at, id);
