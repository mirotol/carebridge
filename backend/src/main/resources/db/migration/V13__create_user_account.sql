-- The people who may log in to the operator UI and the API. There are none until somebody creates one with the
-- command in scripts/users.sh. Senders of messages are not users.
create table user_account (
    -- Lower case, so that "Ada" and "ada" cannot be two people.
    user_name     text        primary key,
    -- Spring Security's format, with the algorithm in front, such as {bcrypt}$2a$10$... Never the password itself.
    password_hash text        not null,
    role          text        not null,
    -- A disabled user cannot log in, but stays here, so that later records can still name them.
    enabled       boolean     not null default true,
    created_at    timestamptz not null default now(),

    constraint user_account_name_allowed
        check (user_name ~ '^[a-z0-9][a-z0-9._-]{0,62}$'),
    constraint user_account_hash_names_algorithm
        check (password_hash ~ '^\{[^}]+\}.'),
    constraint user_account_role_known
        check (role in ('OPERATOR', 'SUPERVISOR'))
);
