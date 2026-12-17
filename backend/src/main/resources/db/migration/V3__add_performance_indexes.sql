CREATE INDEX idx_pkg_status_claimed ON evidence_package (status, claimed_at);
CREATE INDEX idx_pkg_status_updated ON evidence_package (status, updated_at);
CREATE INDEX idx_pkg_final_officer_signed ON evidence_package (final_officer_id, signed_at);
CREATE INDEX idx_pkg_created_at ON evidence_package (created_at);
CREATE INDEX idx_pkg_signed_at ON evidence_package (signed_at);
CREATE INDEX idx_pkg_district_dup_created ON evidence_package (district_code, is_duplicate, created_at);
CREATE INDEX idx_defect_created_at ON preaudit_defect (created_at);
CREATE INDEX idx_signoff_operated_at ON review_signoff_log (operated_at);
