-- R3: severity, the reason it was set and the blast radius, on the existing incidents table (same table, same INC sequence).
-- severity_set_by is 'platform' while the platform computes it, else the name of the person who set it with PATCH
-- /incidents/{id}: a person's severity is not overwritten by a later computation. History: `severity_changed` events.
ALTER TABLE incidents
    ADD COLUMN severity        text,
    ADD COLUMN severity_reason text,
    ADD COLUMN severity_set_by text,
    ADD COLUMN blast_radius    jsonb;
