ALTER TABLE evidence_package ADD COLUMN normalized_plate VARCHAR(32) NULL;
ALTER TABLE evidence_package ADD COLUMN normalized_detected_plate VARCHAR(32) NULL;

UPDATE evidence_package
SET normalized_plate = NULLIF(
    REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(
        UPPER(TRIM(reported_plate)),
        ' ', ''), '·', ''), '•', ''), '・', ''), '.', ''), '．', ''), '-', ''), '－', ''), '_', ''),
    ''
)
WHERE reported_plate IS NOT NULL;

UPDATE evidence_package
SET normalized_detected_plate = NULLIF(
    REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(REPLACE(
        UPPER(TRIM(detected_plate)),
        ' ', ''), '·', ''), '•', ''), '・', ''), '.', ''), '．', ''), '-', ''), '－', ''), '_', ''),
    ''
)
WHERE detected_plate IS NOT NULL;

CREATE INDEX idx_pkg_normalized_plate ON evidence_package (normalized_plate);
CREATE INDEX idx_pkg_normalized_detected_plate ON evidence_package (normalized_detected_plate);
