-- The key directory: a person's keys, one per purpose. The audit key (audit-text) is a key pair whose public half
-- seals the text of the person's audit lines; the memory key (memory) seals their conversations. Only the key
-- service opens wrapped_key; master_key_ref tells a changed master key from a damaged row.
CREATE TABLE person_keys (
    key_id         text PRIMARY KEY CHECK (key_id ~ '^pk_[0-9a-f]{16}$'),
    subject        text NOT NULL CHECK (subject <> ''),          -- the token's sub
    purpose        text NOT NULL CHECK (purpose IN ('audit-text', 'memory')),
    public_key     bytea NOT NULL,                               -- DER SubjectPublicKeyInfo; empty for memory
    wrapped_key    bytea NOT NULL CHECK (octet_length(wrapped_key) > 0),
    provider       text NOT NULL CHECK (provider IN ('secret', 'aws-kms')),
    master_key_ref text NOT NULL CHECK (master_key_ref <> ''),
    created_at     timestamptz NOT NULL DEFAULT now(),
    UNIQUE (subject, purpose),
    -- the key service's bound: the unique index cannot hold a subject of about 2,700 bytes
    CHECK (octet_length(subject) <= 1024),
    CHECK ((purpose = 'audit-text') = (octet_length(public_key) > 0))
);
