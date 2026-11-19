CREATE TABLE IF NOT EXISTS dentists (
    id BIGINT PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    specialty VARCHAR(100) NOT NULL,
    city VARCHAR(100) NOT NULL,
    initials VARCHAR(6) NOT NULL
);
CREATE TABLE IF NOT EXISTS slots (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    dentist_id BIGINT NOT NULL REFERENCES dentists(id),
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
    active_slot BIGINT GENERATED ALWAYS AS (CASE WHEN status='CONFIRMED' THEN slot_id END),
    active_start TIMESTAMP GENERATED ALWAYS AS (CASE WHEN status='CONFIRMED' THEN starts_at END),
    UNIQUE (active_slot),
    UNIQUE (patient_id, active_start)
);
