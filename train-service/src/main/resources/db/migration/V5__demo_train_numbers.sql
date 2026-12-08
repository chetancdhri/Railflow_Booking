-- The original demo trains borrowed real train numbers. Real trains are now imported from RailRadar under their
-- real numbers, so the demo network moves to a reserved "RF" series that Indian Railways never uses.
UPDATE trains SET number = 'RF101', name = 'RailFlow Demo Rajdhani (NDLS-BCT)'  WHERE number = '12952' AND source = 'RAILFLOW';
UPDATE trains SET number = 'RF102', name = 'RailFlow Demo Rajdhani (NDLS-HWH)'  WHERE number = '12302' AND source = 'RAILFLOW';
UPDATE trains SET number = 'RF103', name = 'RailFlow Demo Express (NDLS-SBC)'   WHERE number = '12628' AND source = 'RAILFLOW';
UPDATE trains SET number = 'RF104', name = 'RailFlow Demo Shatabdi (BCT-ADI)'   WHERE number = '12009' AND source = 'RAILFLOW';
