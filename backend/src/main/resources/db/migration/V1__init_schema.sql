CREATE TABLE sys_user (
    id BIGINT PRIMARY KEY,
    username VARCHAR(64) NOT NULL,
    password_hash VARCHAR(255) NOT NULL,
    real_name VARCHAR(64) NOT NULL,
    badge_no VARCHAR(32) NULL,
    phone VARCHAR(32) NULL,
    role VARCHAR(32) NOT NULL,
    status VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_sys_user_username UNIQUE (username)
);

CREATE TABLE evidence_package (
    id BIGINT PRIMARY KEY,
    package_no VARCHAR(40) NOT NULL,
    reporter_id BIGINT NOT NULL,
    reported_plate VARCHAR(32) NOT NULL,
    detected_plate VARCHAR(32) NULL,
    location_text VARCHAR(255) NOT NULL,
    district_code VARCHAR(32) NULL,
    gps_lng DECIMAL(10, 6) NULL,
    gps_lat DECIMAL(10, 6) NULL,
    capture_start_time DATETIME(3) NULL,
    capture_end_time DATETIME(3) NULL,
    description VARCHAR(500) NULL,
    status VARCHAR(32) NOT NULL,
    status_remark VARCHAR(500) NULL,
    is_duplicate TINYINT NOT NULL DEFAULT 0,
    duplicate_of_id BIGINT NULL,
    package_hash VARCHAR(64) NULL,
    completeness_score DECIMAL(5, 2) NULL,
    defect_penalty DECIMAL(5, 2) NULL,
    vision_confidence DECIMAL(5, 2) NULL,
    hotspot_score DECIMAL(5, 2) NULL,
    review_value_score DECIMAL(5, 2) NULL,
    queue_tier VARCHAR(32) NULL,
    system_suggestion VARCHAR(32) NULL,
    ai_degraded TINYINT NOT NULL DEFAULT 0,
    assigned_officer_id BIGINT NULL,
    claimed_at DATETIME(3) NULL,
    final_decision VARCHAR(32) NULL,
    final_officer_id BIGINT NULL,
    signed_at DATETIME(3) NULL,
    version INT NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_evidence_package_no UNIQUE (package_no)
);

CREATE INDEX idx_pkg_reporter ON evidence_package (reporter_id);
CREATE INDEX idx_pkg_status_tier ON evidence_package (status, queue_tier);
CREATE INDEX idx_pkg_plate ON evidence_package (reported_plate);
CREATE INDEX idx_pkg_district_created ON evidence_package (district_code, created_at);
CREATE INDEX idx_pkg_hash ON evidence_package (package_hash);
CREATE INDEX idx_pkg_assigned ON evidence_package (assigned_officer_id, status);

CREATE TABLE evidence_media (
    id BIGINT PRIMARY KEY,
    package_id BIGINT NOT NULL,
    media_type VARCHAR(16) NOT NULL,
    original_filename VARCHAR(255) NOT NULL,
    storage_key VARCHAR(255) NOT NULL,
    mime_type VARCHAR(64) NOT NULL,
    file_size BIGINT NOT NULL,
    sha256_hash VARCHAR(64) NOT NULL,
    width INT NULL,
    height INT NULL,
    duration_sec DECIMAL(8, 2) NULL,
    exif_capture_time DATETIME(3) NULL,
    exif_gps_lng DECIMAL(10, 6) NULL,
    exif_gps_lat DECIMAL(10, 6) NULL,
    camera_model VARCHAR(128) NULL,
    exif_raw_json LONGTEXT NULL,
    keyframes_json LONGTEXT NULL,
    vision_annotations_json LONGTEXT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

CREATE INDEX idx_media_package ON evidence_media (package_id);
CREATE INDEX idx_media_sha256 ON evidence_media (sha256_hash);

CREATE TABLE preaudit_defect (
    id BIGINT PRIMARY KEY,
    package_id BIGINT NOT NULL,
    media_id BIGINT NULL,
    defect_code VARCHAR(64) NOT NULL,
    defect_name VARCHAR(128) NOT NULL,
    severity VARCHAR(16) NOT NULL,
    source VARCHAR(32) NOT NULL,
    rule_basis VARCHAR(255) NULL,
    detail_message VARCHAR(500) NOT NULL,
    bbox_json LONGTEXT NULL,
    confidence DECIMAL(5, 4) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

CREATE INDEX idx_defect_package ON preaudit_defect (package_id);
CREATE INDEX idx_defect_code ON preaudit_defect (defect_code);

CREATE TABLE preaudit_opinion (
    id BIGINT PRIMARY KEY,
    package_id BIGINT NOT NULL,
    summary_text TEXT NOT NULL,
    reasoning_markdown LONGTEXT NOT NULL,
    cited_clauses_json LONGTEXT NULL,
    generation_mode VARCHAR(32) NOT NULL,
    guard_triggered TINYINT NOT NULL DEFAULT 0,
    officer_revised_text TEXT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_preaudit_opinion_package UNIQUE (package_id)
);

CREATE TABLE review_signoff_log (
    id BIGINT PRIMARY KEY,
    package_id BIGINT NOT NULL,
    officer_id BIGINT NOT NULL,
    officer_name VARCHAR(64) NOT NULL,
    officer_badge_no VARCHAR(32) NULL,
    action VARCHAR(32) NOT NULL,
    decision VARCHAR(32) NULL,
    opinion_snapshot TEXT NULL,
    evidence_hash_snapshot VARCHAR(64) NULL,
    client_ip VARCHAR(64) NULL,
    operated_at DATETIME(3) NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

CREATE INDEX idx_signoff_package ON review_signoff_log (package_id);
CREATE INDEX idx_signoff_officer ON review_signoff_log (officer_id, operated_at);

CREATE TABLE rule_config (
    id BIGINT PRIMARY KEY,
    rule_code VARCHAR(64) NOT NULL,
    rule_name VARCHAR(128) NOT NULL,
    rule_value VARCHAR(128) NOT NULL,
    value_type VARCHAR(16) NOT NULL,
    severity VARCHAR(16) NOT NULL,
    legal_basis VARCHAR(255) NULL,
    enabled TINYINT NOT NULL DEFAULT 1,
    description VARCHAR(500) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_rule_config_code UNIQUE (rule_code)
);

CREATE TABLE scoring_weight_config (
    id BIGINT PRIMARY KEY,
    weight_key VARCHAR(64) NOT NULL,
    weight_value DECIMAL(7, 4) NOT NULL,
    description VARCHAR(255) NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_scoring_weight_key UNIQUE (weight_key)
);

CREATE TABLE norm_knowledge_clause (
    id BIGINT PRIMARY KEY,
    clause_code VARCHAR(64) NOT NULL,
    regulation_name VARCHAR(200) NOT NULL,
    article_no VARCHAR(64) NOT NULL,
    clause_text TEXT NOT NULL,
    defect_code_ref VARCHAR(64) NULL,
    template_phrase VARCHAR(500) NOT NULL,
    enabled TINYINT NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_norm_clause_code UNIQUE (clause_code)
);

CREATE INDEX idx_clause_defect_ref ON norm_knowledge_clause (defect_code_ref);
