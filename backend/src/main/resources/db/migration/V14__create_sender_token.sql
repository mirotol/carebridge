-- The tokens that let a sending system post HL7 over HTTP, each for the sources that it may send for. There are
-- none until somebody creates one with the command in scripts/senders.sh. MLLP does not use them.
create table sender_token (
    -- Who holds the token, such as "hospital-a-engine". Same rule as a user name.
    name       text        primary key,
    -- SHA-256 of the token. Never the token itself, which is shown once when it is created.
    token_hash bytea       not null unique,
    -- The names of configured sources (carebridge.hl7.sources), such as hospital-a. A message must name one of
    -- them in MSH-3 and MSH-4.
    sources    text[]      not null,
    created_at timestamptz not null default now(),
    -- A revoked token stops working at once, but stays here, so that its name is never given to another sender
    -- and later records can still name it.
    revoked_at timestamptz,

    constraint sender_token_name_allowed
        check (name ~ '^[a-z0-9][a-z0-9._-]{0,62}$'),
    constraint sender_token_hash_is_sha256
        check (octet_length(token_hash) = 32),
    constraint sender_token_has_sources
        check (cardinality(sources) > 0 and array_position(sources, null) is null)
);
