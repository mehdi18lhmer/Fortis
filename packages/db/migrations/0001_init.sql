-- Fortis initial schema — ARCHITECTURE.md §10.
-- Fortis stores references, caches, and its own data. BOA owns the ledger.

CREATE EXTENSION IF NOT EXISTS vector;   -- pgvector for RAG (§8.7, §14)
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE SCHEMA IF NOT EXISTS customers;
CREATE SCHEMA IF NOT EXISTS accounts;
CREATE SCHEMA IF NOT EXISTS cards;
CREATE SCHEMA IF NOT EXISTS notifications;
CREATE SCHEMA IF NOT EXISTS ai;
CREATE SCHEMA IF NOT EXISTS audit;

CREATE TABLE customers.customer (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  boa_customer_ref text UNIQUE,
  phone           text NOT NULL UNIQUE,
  email           text,
  first_name      text,
  last_name       text,
  language        text NOT NULL DEFAULT 'fr' CHECK (language IN ('ar','fr','en')),
  kyc_status      text NOT NULL DEFAULT 'NOT_STARTED',
  risk_profile    text,
  created_at      timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE customers.consent (
  id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  customer_id uuid NOT NULL REFERENCES customers.customer(id),
  kind        text NOT NULL,
  granted     boolean NOT NULL,
  recorded_at timestamptz NOT NULL DEFAULT now()
);

-- Reference to the BOA account. No balance column: BOA is the source of truth.
CREATE TABLE accounts.account_ref (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  customer_id     uuid NOT NULL REFERENCES customers.customer(id),
  boa_account_ref text NOT NULL UNIQUE,
  iban            text NOT NULL,
  created_at      timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE accounts.transfer (
  id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  idempotency_key  text NOT NULL UNIQUE,
  customer_id      uuid NOT NULL REFERENCES customers.customer(id),
  status           text NOT NULL CHECK (status IN ('DRAFT','PENDING_AUTH','SUBMITTED','COMPLETED','FAILED','REJECTED')),
  amount_minor     bigint NOT NULL CHECK (amount_minor > 0),
  currency         text NOT NULL DEFAULT 'MAD',
  to_iban          text NOT NULL,
  beneficiary_name text NOT NULL,
  boa_transfer_ref text,
  prepared_by_ai   boolean NOT NULL DEFAULT false,
  created_at       timestamptz NOT NULL DEFAULT now(),
  updated_at       timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE accounts.transaction_enrichment (
  boa_transaction_ref text PRIMARY KEY,
  merchant            text,
  category            text,
  location            text,
  classified_by       text NOT NULL, -- 'rules' | 'llm' | 'human'
  updated_at          timestamptz NOT NULL DEFAULT now()
);

-- Tokens only. Never PAN, CVV, or PIN (§6.6).
CREATE TABLE cards.card_ref (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  customer_id     uuid NOT NULL REFERENCES customers.customer(id),
  processor_token text NOT NULL UNIQUE,
  last4           char(4) NOT NULL,
  type            text NOT NULL CHECK (type IN ('VIRTUAL','PHYSICAL')),
  created_at      timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE notifications.notification (
  id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  customer_id uuid NOT NULL REFERENCES customers.customer(id),
  channel     text NOT NULL CHECK (channel IN ('PUSH','SMS','EMAIL','IN_APP')),
  template    text NOT NULL,
  status      text NOT NULL DEFAULT 'QUEUED',
  created_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE ai.knowledge_chunk (
  id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  source     text NOT NULL,
  language   text NOT NULL,
  content    text NOT NULL,
  embedding  vector(1024),
  created_at timestamptz NOT NULL DEFAULT now()
);

-- Immutable audit log (§6.11, §15 rule 9). Append-only: no UPDATE/DELETE.
CREATE TABLE audit.event (
  id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  actor_kind  text NOT NULL CHECK (actor_kind IN ('customer','admin','system','ai')),
  actor_id    text NOT NULL,
  action      text NOT NULL,
  target      text,
  detail      jsonb NOT NULL DEFAULT '{}',
  occurred_at timestamptz NOT NULL DEFAULT now()
);

CREATE FUNCTION audit.forbid_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'audit.event is append-only';
END $$;

CREATE TRIGGER audit_event_immutable
  BEFORE UPDATE OR DELETE ON audit.event
  FOR EACH ROW EXECUTE FUNCTION audit.forbid_change();
