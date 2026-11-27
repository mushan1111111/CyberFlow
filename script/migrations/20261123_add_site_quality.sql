-- Homepage quality screening data.
CREATE TABLE IF NOT EXISTS site_quality_latest (
    site_id BIGINT NOT NULL,
    checked_domain VARCHAR(255) COLLATE utf8mb4_0900_bin NOT NULL,
    last_attempt_task_id VARCHAR(64) NOT NULL,
    last_attempt_rule_version VARCHAR(24) NOT NULL,
    last_attempt_at DATETIME(6) NOT NULL,
    last_attempt_result ENUM('SUCCESS', 'FAILED', 'SKIPPED') NOT NULL,
    last_attempt_reason VARCHAR(48) NULL,
    last_attempt_issue JSON NULL,
    last_valid_task_id VARCHAR(64) NULL,
    last_valid_at DATETIME(6) NULL,
    last_valid_rule_version VARCHAR(24) NULL,
    last_valid_grade ENUM('CRITICAL', 'IMPROVE', 'CLEAN', 'REVIEW') NULL,
    last_valid_coverage ENUM('ANALYZED', 'REVIEW') NULL,
    last_valid_review_reason VARCHAR(48) NULL,
    last_valid_issues JSON NULL,
    PRIMARY KEY (site_id),
    UNIQUE KEY uk_quality_latest_identity (site_id, checked_domain),
    KEY idx_quality_latest_attempt (last_attempt_at, site_id),
    CONSTRAINT chk_quality_latest_attempt CHECK (
        (last_attempt_result = 'SUCCESS' AND last_attempt_reason IS NULL) OR
        (last_attempt_result <> 'SUCCESS' AND last_attempt_reason IS NOT NULL)
    ),
    CONSTRAINT chk_quality_latest_valid CHECK (
        (last_valid_task_id IS NULL AND last_valid_at IS NULL
            AND last_valid_rule_version IS NULL AND last_valid_grade IS NULL
            AND last_valid_coverage IS NULL AND last_valid_review_reason IS NULL
            AND last_valid_issues IS NULL) OR
        (last_valid_task_id IS NOT NULL AND last_valid_at IS NOT NULL
            AND last_valid_rule_version IS NOT NULL AND last_valid_grade IS NOT NULL
            AND last_valid_coverage IS NOT NULL AND last_valid_issues IS NOT NULL
            AND last_valid_at <= last_attempt_at
            AND JSON_TYPE(last_valid_issues) = 'ARRAY' AND JSON_LENGTH(last_valid_issues) <= 15)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS site_quality_confirmation (
    site_id BIGINT NOT NULL,
    checked_domain VARCHAR(255) COLLATE utf8mb4_0900_bin NOT NULL,
    rule_code VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    confirmation_type ENUM('ACKNOWLEDGED', 'INTENTIONAL') NOT NULL,
    subject_host VARCHAR(253) NULL,
    confirmed_by BIGINT NOT NULL,
    confirmed_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    note VARCHAR(500) NULL,
    PRIMARY KEY (site_id, rule_code),
    KEY idx_quality_confirmation_identity (site_id, checked_domain),
    CONSTRAINT fk_quality_confirmation_latest FOREIGN KEY (site_id, checked_domain)
        REFERENCES site_quality_latest (site_id, checked_domain) ON DELETE CASCADE,
    CONSTRAINT chk_quality_confirmation_time CHECK (expires_at > confirmed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS site_quality_snapshot (
    site_id BIGINT NOT NULL,
    checked_domain VARCHAR(255) COLLATE utf8mb4_0900_bin NOT NULL,
    task_id VARCHAR(64) NOT NULL,
    checked_at DATETIME(6) NOT NULL,
    rule_version VARCHAR(24) NOT NULL,
    grade ENUM('CRITICAL', 'IMPROVE', 'CLEAN', 'REVIEW') NOT NULL,
    coverage ENUM('ANALYZED', 'REVIEW') NOT NULL,
    review_reason VARCHAR(48) NULL,
    issues JSON NOT NULL,
    PRIMARY KEY (site_id, task_id),
    KEY idx_quality_snapshot_identity (site_id, checked_domain),
    KEY idx_quality_snapshot_order (site_id, checked_at DESC, task_id DESC),
    CONSTRAINT fk_quality_snapshot_latest FOREIGN KEY (site_id, checked_domain)
        REFERENCES site_quality_latest (site_id, checked_domain) ON DELETE CASCADE,
    CONSTRAINT chk_quality_snapshot_issues CHECK (JSON_TYPE(issues) = 'ARRAY' AND JSON_LENGTH(issues) <= 15)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
