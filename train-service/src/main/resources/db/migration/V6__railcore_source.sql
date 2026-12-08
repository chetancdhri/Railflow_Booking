-- Live data now comes from RailCore (ir.railcore.tech). Trains and stations imported earlier are the same real
-- Indian Railways records, so they keep working under the new source label.
UPDATE trains   SET source = 'RAILCORE' WHERE source = 'RAILRADAR';
UPDATE stations SET source = 'RAILCORE' WHERE source = 'RAILRADAR';
