-- For the newest message of each source, which says how long a source has been silent. Without it, a source that sent
-- its last message long ago costs a look at every message since. The ID orders messages that arrived at the same
-- moment, as in inbound_message_newest.
create index inbound_message_source on inbound_message (source, received_at, id);
