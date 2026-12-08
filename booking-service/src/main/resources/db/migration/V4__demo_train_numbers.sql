-- train-service V5 moved the demo trains to the "RF" series so they never collide with real (RailRadar) trains.
-- Bookings store the train number and name denormalised; relabel the ones made on the old demo trains. Matching on
-- the old demo name keeps bookings on the real trains of the same number untouched.
UPDATE bookings SET train_number = 'RF101', train_name = 'RailFlow Demo Rajdhani (NDLS-BCT)'
 WHERE train_number = '12952' AND train_name = 'NDLS-BCT Rajdhani Express';
UPDATE bookings SET train_number = 'RF102', train_name = 'RailFlow Demo Rajdhani (NDLS-HWH)'
 WHERE train_number = '12302' AND train_name = 'NDLS-HWH Rajdhani Express';
UPDATE bookings SET train_number = 'RF103', train_name = 'RailFlow Demo Express (NDLS-SBC)'
 WHERE train_number = '12628' AND train_name = 'Karnataka Express';
UPDATE bookings SET train_number = 'RF104', train_name = 'RailFlow Demo Shatabdi (BCT-ADI)'
 WHERE train_number = '12009' AND train_name = 'BCT-ADI Shatabdi Express';
