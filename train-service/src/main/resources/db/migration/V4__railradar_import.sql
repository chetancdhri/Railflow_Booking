-- Trains and stations can now come from the RailRadar timetable as well as from admins.
ALTER TABLE trains   ADD COLUMN source      VARCHAR(20) NOT NULL DEFAULT 'RAILFLOW';
ALTER TABLE trains   ADD COLUMN run_days    VARCHAR(40);              -- e.g. 'mon,wed,fri'; NULL = every day
ALTER TABLE trains   ADD COLUMN imported_at TIMESTAMPTZ;
ALTER TABLE stations ADD COLUMN source      VARCHAR(20) NOT NULL DEFAULT 'RAILFLOW';

-- ~13k stations after a directory sync: keep autocomplete an index lookup.
CREATE INDEX idx_stations_code_prefix ON stations (code text_pattern_ops);
CREATE INDEX idx_stations_name_lower  ON stations (lower(name) text_pattern_ops);
