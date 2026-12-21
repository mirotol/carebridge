-- The sender token that a message came with over HTTP, by its name. Null for MLLP, which has no token, and for
-- messages from before this column. Written with the message, so that a stored message always says who sent it.
alter table inbound_message add column sent_by text;
