-- Phase 1 schema for the discovery service (DSS-lite).
-- Moves into Flyway migrations in discovery-service during Phase 2.
CREATE EXTENSION IF NOT EXISTS postgis;
CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE operational_intents (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    uss_id        TEXT        NOT NULL,
    state         TEXT        NOT NULL
                  CHECK (state IN ('ACCEPTED','ACTIVATED','NONCONFORMING','CONTINGENT','ENDED','CANCELLED')),
    footprint     geometry(Polygon, 4326) NOT NULL,
    alt_min_m     DOUBLE PRECISION NOT NULL,
    alt_max_m     DOUBLE PRECISION NOT NULL,
    time_start    TIMESTAMPTZ NOT NULL,
    time_end      TIMESTAMPTZ NOT NULL,
    version       INTEGER     NOT NULL DEFAULT 1,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (alt_max_m >= alt_min_m),
    CHECK (time_end > time_start),
    CHECK (ST_IsValid(footprint))
);

-- Spatial and temporal indexes drive conflict queries.
CREATE INDEX idx_intents_footprint ON operational_intents USING GIST (footprint);
CREATE INDEX idx_intents_time ON operational_intents
    USING GIST (tstzrange(time_start, time_end));
CREATE INDEX idx_intents_uss ON operational_intents (uss_id);
CREATE INDEX idx_intents_active ON operational_intents (state)
    WHERE state IN ('ACCEPTED','ACTIVATED','NONCONFORMING','CONTINGENT');

CREATE TABLE subscriptions (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    uss_id      TEXT        NOT NULL,
    footprint   geometry(Polygon, 4326) NOT NULL,
    time_start  TIMESTAMPTZ NOT NULL,
    time_end    TIMESTAMPTZ NOT NULL,
    callback_url TEXT       NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (time_end > time_start),
    CHECK (ST_IsValid(footprint))
);
CREATE INDEX idx_subs_footprint ON subscriptions USING GIST (footprint);

CREATE TABLE audit_log (
    id          BIGSERIAL PRIMARY KEY,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    uss_id      TEXT        NOT NULL,
    event_type  TEXT        NOT NULL,
    subject_id  UUID,
    payload     JSONB       NOT NULL DEFAULT '{}'::jsonb
);
CREATE INDEX idx_audit_time ON audit_log (occurred_at);
CREATE INDEX idx_audit_type ON audit_log (event_type);

-- Reference conflict query. The Java layer and this SQL must agree; Phase 2
-- integration tests assert equivalence against Volume4D.conflictsWith().
--   :buf_h = horizontal minimum (m), :buf_t = temporal buffer (s), :buf_v = vertical minimum (m)
CREATE OR REPLACE FUNCTION find_conflicting_intents(
    p_footprint geometry,
    p_alt_min   DOUBLE PRECISION,
    p_alt_max   DOUBLE PRECISION,
    p_start     TIMESTAMPTZ,
    p_end       TIMESTAMPTZ,
    p_buf_h     DOUBLE PRECISION,
    p_buf_v     DOUBLE PRECISION,
    p_buf_t     DOUBLE PRECISION
) RETURNS SETOF operational_intents AS $$
    SELECT oi.*
    FROM operational_intents oi
    WHERE oi.state IN ('ACCEPTED','ACTIVATED','NONCONFORMING','CONTINGENT')
      AND ST_DWithin(oi.footprint::geography, p_footprint::geography, p_buf_h)
      AND oi.alt_min_m <= p_alt_max + p_buf_v
      AND oi.alt_max_m >= p_alt_min - p_buf_v
      AND oi.time_start <= p_end   + make_interval(secs => p_buf_t)
      AND oi.time_end   >= p_start - make_interval(secs => p_buf_t);
$$ LANGUAGE sql STABLE;
