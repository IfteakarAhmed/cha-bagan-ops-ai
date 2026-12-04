-- "newest event of this type" (slo_config_changed, indicator_computed) must not scan the whole append-only log.
CREATE INDEX events_type_id_idx ON events (type, id DESC);
