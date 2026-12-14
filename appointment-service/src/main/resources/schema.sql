CREATE TABLE IF NOT EXISTS slots (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    dentist_id BIGINT NOT NULL,
    starts_at TIMESTAMP NOT NULL,
    retired BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE (dentist_id, starts_at)
);
CREATE TABLE IF NOT EXISTS appointments (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    slot_id BIGINT NOT NULL REFERENCES slots(id),
    patient_id BIGINT NOT NULL,
    patient_name VARCHAR(100) NOT NULL,
    starts_at TIMESTAMP NOT NULL,
    status VARCHAR(12) NOT NULL DEFAULT 'CONFIRMED' CHECK (status IN ('CONFIRMED','CANCELLED')),
    active_slot BIGINT GENERATED ALWAYS AS (CASE WHEN status='CONFIRMED' THEN slot_id END) STORED,
    active_start TIMESTAMP GENERATED ALWAYS AS (CASE WHEN status='CONFIRMED' THEN starts_at END) STORED,
    UNIQUE (active_slot),
    UNIQUE (patient_id, active_start)
);

CREATE TABLE IF NOT EXISTS waiting_list (
 id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
 patient_id BIGINT NOT NULL, dentist_id BIGINT NOT NULL,
 requested_date DATE NOT NULL,
 created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
 status VARCHAR(20) NOT NULL DEFAULT 'WAITING'
    CHECK (status IN ('WAITING','OFFERED','CONFIRMED','EXPIRED','CANCELLED')),
 offered_slot_id BIGINT REFERENCES slots(id),
 expires_at TIMESTAMPTZ
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_waiting_list_active
 ON waiting_list(patient_id,dentist_id,requested_date)
 WHERE status IN ('WAITING','OFFERED');
CREATE INDEX IF NOT EXISTS idx_waiting_list_priority
 ON waiting_list(dentist_id,requested_date,status,created_at,id);
CREATE UNIQUE INDEX IF NOT EXISTS uq_waiting_list_offer
 ON waiting_list(offered_slot_id) WHERE status='OFFERED';
