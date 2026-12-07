-- Demo network. Offsets are minutes after the train leaves its origin.
INSERT INTO stations (code, name, city) VALUES
 ('NDLS', 'New Delhi', 'New Delhi'), ('BCT', 'Mumbai Central', 'Mumbai'), ('KOTA', 'Kota Junction', 'Kota'),
 ('RTM', 'Ratlam Junction', 'Ratlam'), ('BRC', 'Vadodara Junction', 'Vadodara'), ('ST', 'Surat', 'Surat'),
 ('CNB', 'Kanpur Central', 'Kanpur'), ('PRYJ', 'Prayagraj Junction', 'Prayagraj'),
 ('DDU', 'Pt. Deen Dayal Upadhyaya Junction', 'Mughalsarai'), ('GAYA', 'Gaya Junction', 'Gaya'),
 ('DHN', 'Dhanbad Junction', 'Dhanbad'), ('HWH', 'Howrah Junction', 'Kolkata'), ('AGC', 'Agra Cantt', 'Agra'),
 ('BPL', 'Bhopal Junction', 'Bhopal'), ('NGP', 'Nagpur Junction', 'Nagpur'), ('GTL', 'Guntakal Junction', 'Guntakal'),
 ('SBC', 'KSR Bengaluru', 'Bengaluru'), ('ADI', 'Ahmedabad Junction', 'Ahmedabad');

INSERT INTO trains (number, name, train_type, departure_time) VALUES
 ('12952', 'NDLS-BCT Rajdhani Express', 'RAJDHANI', '16:55'),
 ('12302', 'NDLS-HWH Rajdhani Express', 'RAJDHANI', '16:50'),
 ('12628', 'Karnataka Express', 'SUPERFAST', '20:20'),
 ('12009', 'BCT-ADI Shatabdi Express', 'SHATABDI', '06:20');

INSERT INTO train_coaches (train_id, coach_code, coach_type, seat_count)
SELECT t.id, c.code, c.type, c.seats FROM trains t JOIN (VALUES
 ('12952', 'H1', 'AC1', 24), ('12952', 'A1', 'AC2', 48), ('12952', 'A2', 'AC2', 48),
 ('12952', 'B1', 'AC3', 64), ('12952', 'B2', 'AC3', 64), ('12952', 'B3', 'AC3', 64),
 ('12302', 'A1', 'AC2', 48), ('12302', 'B1', 'AC3', 64), ('12302', 'B2', 'AC3', 64),
 ('12628', 'A1', 'AC2', 48), ('12628', 'B1', 'AC3', 64), ('12628', 'S1', 'SL', 72), ('12628', 'S2', 'SL', 72),
 ('12628', 'S3', 'SL', 72),
 ('12009', 'E1', 'AC1', 56), ('12009', 'C1', 'CC', 78), ('12009', 'C2', 'CC', 78), ('12009', 'C3', 'CC', 78)
) AS c(train, code, type, seats) ON t.number = c.train;

INSERT INTO route_stops (train_id, station_id, stop_sequence, arrival_offset_min, departure_offset_min, distance_km)
SELECT t.id, s.id, r.seq, r.arr, r.dep, r.km FROM (VALUES
 ('12952', 'NDLS', 0, NULL, 0, 0), ('12952', 'KOTA', 1, 270, 275, 465), ('12952', 'RTM', 2, 450, 453, 731),
 ('12952', 'BRC', 3, 620, 630, 992), ('12952', 'ST', 4, 730, 735, 1121), ('12952', 'BCT', 5, 935, NULL, 1386),
 ('12302', 'NDLS', 0, NULL, 0, 0), ('12302', 'CNB', 1, 285, 290, 440), ('12302', 'PRYJ', 2, 400, 402, 634),
 ('12302', 'DDU', 3, 555, 565, 787), ('12302', 'GAYA', 4, 700, 702, 991), ('12302', 'DHN', 5, 820, 825, 1189),
 ('12302', 'HWH', 6, 1065, NULL, 1451),
 ('12628', 'NDLS', 0, NULL, 0, 0), ('12628', 'AGC', 1, 195, 200, 195), ('12628', 'BPL', 2, 560, 570, 702),
 ('12628', 'NGP', 3, 900, 910, 1092), ('12628', 'GTL', 4, 1900, 1910, 2050), ('12628', 'SBC', 5, 2260, NULL, 2410),
 ('12009', 'BCT', 0, NULL, 0, 0), ('12009', 'ST', 1, 160, 165, 263), ('12009', 'BRC', 2, 260, 265, 392),
 ('12009', 'ADI', 3, 375, NULL, 491)
) AS r(train, station, seq, arr, dep, km)
JOIN trains t ON t.number = r.train
JOIN stations s ON s.code = r.station;

-- Daily runs for the next 120 days.
INSERT INTO train_runs (train_id, run_date)
SELECT t.id, d::date FROM trains t
CROSS JOIN generate_series(CURRENT_DATE, CURRENT_DATE + 120, INTERVAL '1 day') AS d;
