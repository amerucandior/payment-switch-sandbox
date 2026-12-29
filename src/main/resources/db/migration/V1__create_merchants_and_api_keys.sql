-- V1: Merchants and scoped SHA-256 hashed synthetic API keys

CREATE TABLE merchants (
    id UUID PRIMARY KEY,
    code VARCHAR(64) NOT NULL UNIQUE,
    name VARCHAR(128) NOT NULL,
    status VARCHAR(24) NOT NULL CHECK (status IN ('ACTIVE', 'SUSPENDED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE api_keys (
    id UUID PRIMARY KEY,
    merchant_id UUID NULL REFERENCES merchants(id) ON DELETE RESTRICT,
    role VARCHAR(24) NOT NULL CHECK (role IN ('MERCHANT', 'OPERATOR')),
    key_prefix VARCHAR(16) NOT NULL,
    key_sha256 CHAR(64) NOT NULL UNIQUE,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_api_key_merchant_role CHECK (
        (role = 'MERCHANT' AND merchant_id IS NOT NULL)
        OR (role = 'OPERATOR' AND merchant_id IS NULL)
    )
);

CREATE INDEX idx_api_keys_active_hash ON api_keys (key_sha256) WHERE active = TRUE;
