CREATE TABLE IF NOT EXISTS sys_user (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 username VARCHAR(64) NOT NULL UNIQUE,
 password_hash VARCHAR(100) NOT NULL,
 display_name VARCHAR(100) NOT NULL,
 role VARCHAR(20) NOT NULL DEFAULT 'USER',
 enabled TINYINT(1) NOT NULL DEFAULT 1,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS auth_session (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 token_hash CHAR(64) NOT NULL UNIQUE,
 user_id BIGINT NOT NULL,
 expires_at DATETIME NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 CONSTRAINT fk_auth_session_user FOREIGN KEY(user_id) REFERENCES sys_user(id) ON DELETE CASCADE,
 INDEX idx_auth_session_expiry(expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS patient (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 patient_code VARCHAR(100) NOT NULL UNIQUE,
 patient_name VARCHAR(100),
 sex VARCHAR(20),
 birth_date DATE,
 notes TEXT,
 created_by BIGINT,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
 INDEX idx_patient_code(patient_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS clinical_record (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 patient_id BIGINT NOT NULL,
 record_date DATE NOT NULL,
 source VARCHAR(100),
 notes TEXT,
 features_json JSON NOT NULL,
 created_by BIGINT,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
 CONSTRAINT fk_clinical_patient FOREIGN KEY(patient_id) REFERENCES patient(id),
 INDEX idx_clinical_patient_date(patient_id, record_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS diagnosis_record (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 patient_id BIGINT NOT NULL,
 diagnosis_time DATETIME NOT NULL,
 diagnosis_text TEXT NOT NULL,
 created_by BIGINT,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
 CONSTRAINT fk_diagnosis_patient FOREIGN KEY(patient_id) REFERENCES patient(id),
 INDEX idx_diagnosis_patient_time(patient_id, diagnosis_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mri_exam (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 patient_id BIGINT NOT NULL,
 exam_date DATE NOT NULL,
 status VARCHAR(30) NOT NULL DEFAULT 'UPLOADING',
 validation_message LONGTEXT,
 notes TEXT,
 created_by BIGINT,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
 CONSTRAINT fk_mri_patient FOREIGN KEY(patient_id) REFERENCES patient(id),
 INDEX idx_mri_patient_date(patient_id, exam_date),
 INDEX idx_mri_status(status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS mri_file (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 exam_id BIGINT NOT NULL,
 file_role VARCHAR(20) NOT NULL,
 original_name VARCHAR(512) NOT NULL,
 internal_name VARCHAR(255) NOT NULL,
 storage_path VARCHAR(1000) NOT NULL,
 extension VARCHAR(20) NOT NULL,
 size_bytes BIGINT NOT NULL,
 sha256 CHAR(64) NOT NULL,
 metadata_json JSON,
 uploaded_by BIGINT,
 uploaded_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 UNIQUE KEY uk_exam_role(exam_id,file_role),
 INDEX idx_mri_sha(sha256),
 CONSTRAINT fk_mri_file_exam FOREIGN KEY(exam_id) REFERENCES mri_exam(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS model_info (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 model_code VARCHAR(150) NOT NULL UNIQUE,
 model_name VARCHAR(200) NOT NULL,
 model_version VARCHAR(100) NOT NULL,
 model_root VARCHAR(255) NOT NULL,
 model_key VARCHAR(255) NOT NULL,
 prediction_target VARCHAR(255) NOT NULL,
 feature_requirements_json JSON NOT NULL,
 image_requirements_json JSON,
 decision_threshold DECIMAL(10,8),
 description TEXT,
 enabled TINYINT(1) NOT NULL DEFAULT 1,
 discovered_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS prediction_task (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 task_no VARCHAR(64) NOT NULL UNIQUE,
 patient_id BIGINT NOT NULL,
 mri_exam_id BIGINT NOT NULL,
 clinical_record_id BIGINT,
 model_id BIGINT NOT NULL,
 status VARCHAR(30) NOT NULL,
 progress INT NOT NULL DEFAULT 0,
 progress_message VARCHAR(500),
 input_snapshot_json JSON NOT NULL,
 manual_features_json JSON,
 result_json LONGTEXT,
 explanation_json LONGTEXT,
 visualization_json LONGTEXT,
 visualization_artifact_path VARCHAR(1000),
 visualization_artifact_sha256 CHAR(64),
 visualization_artifact_size BIGINT,
 visualization_artifact_version VARCHAR(30),
 error_message LONGTEXT,
 created_by BIGINT,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 started_at DATETIME,
 completed_at DATETIME,
 duration_ms BIGINT,
 CONSTRAINT fk_task_patient FOREIGN KEY(patient_id) REFERENCES patient(id),
 CONSTRAINT fk_task_mri FOREIGN KEY(mri_exam_id) REFERENCES mri_exam(id),
 CONSTRAINT fk_task_clinical FOREIGN KEY(clinical_record_id) REFERENCES clinical_record(id),
 CONSTRAINT fk_task_model FOREIGN KEY(model_id) REFERENCES model_info(id),
 INDEX idx_task_status(status),
 INDEX idx_task_patient(patient_id),
 INDEX idx_task_mri_model(mri_exam_id,model_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS report_snapshot (
 prediction_task_id BIGINT PRIMARY KEY,
 render_version VARCHAR(30) NOT NULL,
 source_digest CHAR(64) NOT NULL,
 axial_path VARCHAR(1000) NOT NULL,
 coronal_path VARCHAR(1000) NOT NULL,
 sagittal_path VARCHAR(1000) NOT NULL,
 image_width INT NOT NULL,
 image_height INT NOT NULL,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
 CONSTRAINT fk_report_snapshot_task FOREIGN KEY(prediction_task_id) REFERENCES prediction_task(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS report (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 report_no VARCHAR(64) NOT NULL UNIQUE,
 prediction_task_id BIGINT NOT NULL,
 file_path VARCHAR(1000) NOT NULL,
 report_version VARCHAR(30) NOT NULL,
 generated_by BIGINT,
 generated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 CONSTRAINT fk_report_task FOREIGN KEY(prediction_task_id) REFERENCES prediction_task(id),
 INDEX idx_report_task(prediction_task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS operation_log (
 id BIGINT PRIMARY KEY AUTO_INCREMENT,
 user_id BIGINT,
 username VARCHAR(64),
 action VARCHAR(100) NOT NULL,
 object_type VARCHAR(100),
 object_id VARCHAR(100),
 success TINYINT(1) NOT NULL,
 detail LONGTEXT,
 created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
 INDEX idx_log_created(created_at),
 INDEX idx_log_action(action),
 INDEX idx_log_user(username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
