CREATE TABLE ingest_batch (
    request_no VARCHAR(64) COLLATE utf8mb4_0900_as_cs NOT NULL,
    owner VARCHAR(12) NOT NULL DEFAULT 'ADMIN',
    content_hash VARCHAR(64) NOT NULL,
    received_at DATETIME(3) NOT NULL,
    finished_at DATETIME(3) NULL,
    total_count INT NOT NULL,
    dictionary_version BIGINT NOT NULL DEFAULT 1,
    PRIMARY KEY (request_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE disaster_record (
    record_id BIGINT NOT NULL AUTO_INCREMENT,
    business_code CHAR(36) COLLATE utf8mb4_0900_as_cs NOT NULL,
    current_version_id BIGINT NULL,
    last_version_no INT NOT NULL DEFAULT 0,
    archived_at DATETIME(3) NULL,
    restored_version_id BIGINT NULL,
    PRIMARY KEY (record_id),
    CONSTRAINT uq_disaster_record_business_code UNIQUE (business_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE record_version (
    version_id BIGINT NOT NULL AUTO_INCREMENT,
    record_id BIGINT NOT NULL,
    version_no INT NOT NULL,
    effective_at DATETIME(3) NOT NULL,
    quality_status VARCHAR(12) NOT NULL,
    payload LONGTEXT NOT NULL,
    PRIMARY KEY (version_id),
    CONSTRAINT uq_record_version_record_no UNIQUE (record_id, version_no),
    CONSTRAINT fk_record_version_record FOREIGN KEY (record_id) REFERENCES disaster_record(record_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE ingest_item (
    request_no VARCHAR(64) COLLATE utf8mb4_0900_as_cs NOT NULL,
    line_no INT NOT NULL,
    input_json LONGTEXT NOT NULL,
    outcome_json LONGTEXT NULL,
    PRIMARY KEY (request_no, line_no),
    CONSTRAINT fk_ingest_item_batch FOREIGN KEY (request_no) REFERENCES ingest_batch(request_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE delivery_policy (
    policy_id INT NOT NULL,
    live_days INT NOT NULL,
    active_dict_version BIGINT NULL,
    PRIMARY KEY (policy_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE dictionary_release (
    version_id BIGINT NOT NULL AUTO_INCREMENT,
    published_at DATETIME(3) NOT NULL,
    entries LONGTEXT NOT NULL,
    base_version BIGINT NULL,
    PRIMARY KEY (version_id)
) ENGINE=InnoDB AUTO_INCREMENT=2 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE practice_account (
    username VARCHAR(40) COLLATE utf8mb4_0900_as_cs NOT NULL,
    password_hash VARCHAR(180) NOT NULL,
    account_role VARCHAR(16) NOT NULL,
    region_prefix VARCHAR(12) NULL,
    event_code VARCHAR(26) NULL,
    enabled BOOLEAN NOT NULL,
    revision VARCHAR(36) NOT NULL,
    PRIMARY KEY (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE practice_event (
    log_id BIGINT NOT NULL AUTO_INCREMENT,
    occurred_at DATETIME(3) NOT NULL,
    actor VARCHAR(40) COLLATE utf8mb4_0900_as_cs NOT NULL,
    action VARCHAR(30) NOT NULL,
    subject VARCHAR(150) NOT NULL,
    request_no VARCHAR(64) COLLATE utf8mb4_0900_as_cs NULL,
    result VARCHAR(16) NOT NULL DEFAULT 'SUCCESS',
    detail LONGTEXT NOT NULL,
    PRIMARY KEY (log_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE backup_job (
    backup_id BIGINT NOT NULL AUTO_INCREMENT,
    backup_type VARCHAR(16) NOT NULL,
    actor VARCHAR(40) COLLATE utf8mb4_0900_as_cs NOT NULL,
    started_at DATETIME(3) NOT NULL,
    finished_at DATETIME(3) NULL,
    location VARCHAR(255) NOT NULL,
    checksum CHAR(64) NULL,
    record_count INT NOT NULL DEFAULT 0,
    version_count INT NOT NULL DEFAULT 0,
    media_count INT NOT NULL DEFAULT 0,
    size_bytes BIGINT NOT NULL DEFAULT 0,
    status VARCHAR(16) NOT NULL,
    error_msg VARCHAR(255) NULL,
    manifest LONGTEXT NULL,
    PRIMARY KEY (backup_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE restore_job (
    restore_id BIGINT NOT NULL AUTO_INCREMENT,
    backup_id BIGINT NOT NULL,
    actor VARCHAR(40) COLLATE utf8mb4_0900_as_cs NOT NULL,
    recovery_point DATETIME(3) NULL,
    started_at DATETIME(3) NOT NULL,
    finished_at DATETIME(3) NULL,
    rpo_seconds BIGINT NULL,
    rto_ms BIGINT NULL,
    verify_result VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL,
    diff_report LONGTEXT NULL,
    PRIMARY KEY (restore_id),
    CONSTRAINT fk_restore_job_backup FOREIGN KEY (backup_id) REFERENCES backup_job(backup_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE media_asset (
    version_id BIGINT NOT NULL,
    file_name VARCHAR(160) NOT NULL,
    mime_type VARCHAR(80) NOT NULL,
    content LONGBLOB NOT NULL,
    PRIMARY KEY (version_id),
    CONSTRAINT fk_media_asset_version FOREIGN KEY (version_id) REFERENCES record_version(version_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE output_request (
    request_no VARCHAR(64) COLLATE utf8mb4_0900_as_cs NOT NULL,
    requester VARCHAR(40) COLLATE utf8mb4_0900_as_cs NOT NULL,
    filter LONGTEXT NOT NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (requester, request_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE output_batch (
    requester VARCHAR(40) COLLATE utf8mb4_0900_as_cs NOT NULL,
    request_no VARCHAR(64) COLLATE utf8mb4_0900_as_cs NOT NULL,
    batch_no INT NOT NULL,
    payload LONGTEXT NOT NULL,
    state VARCHAR(16) NOT NULL,
    attempts INT NOT NULL,
    failure_reason VARCHAR(240) NULL,
    sent_at DATETIME(3) NULL,
    PRIMARY KEY (requester, request_no, batch_no),
    CONSTRAINT fk_output_batch_request FOREIGN KEY (requester, request_no) REFERENCES output_request(requester, request_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE ingest_correction (
    request_no VARCHAR(64) COLLATE utf8mb4_0900_as_cs NOT NULL,
    line_no INT NOT NULL,
    version_id BIGINT NOT NULL,
    PRIMARY KEY (request_no, line_no),
    CONSTRAINT fk_ingest_correction_item FOREIGN KEY (request_no, line_no) REFERENCES ingest_item(request_no, line_no),
    CONSTRAINT fk_ingest_correction_version FOREIGN KEY (version_id) REFERENCES record_version(version_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE INDEX ingest_batch_pending_idx ON ingest_batch(finished_at, received_at);
CREATE INDEX record_version_record_eff_idx ON record_version(record_id, effective_at);
CREATE INDEX disaster_record_archived_idx ON disaster_record(archived_at);
CREATE INDEX disaster_record_current_ver_idx ON disaster_record(current_version_id);
CREATE INDEX practice_event_occurred_idx ON practice_event(occurred_at);
CREATE INDEX practice_event_actor_idx ON practice_event(actor);
CREATE INDEX practice_event_action_idx ON practice_event(action);
CREATE INDEX practice_event_request_idx ON practice_event(request_no);
