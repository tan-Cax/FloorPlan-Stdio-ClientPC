-- ============================================================================
--  clientPC 本地项目库
--  说明：
--    1. 原图、缩略图、标注全部在本机，不上传服务器；
--    2. 标注 JSON 以 TEXT 存储，后续再拆 raw/normalized；
--    3. 时间字段为 epoch millis。
-- ============================================================================

PRAGMA journal_mode = WAL;
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS projects (
    id                        TEXT PRIMARY KEY,
    name                      TEXT    NOT NULL,
    created_at                INTEGER NOT NULL,
    updated_at                INTEGER NOT NULL,

    plan_file                 TEXT,
    plan_original_name        TEXT,
    plan_content_type         TEXT,
    plan_width                INTEGER,
    plan_height               INTEGER,
    thumbnail_file            TEXT,

    calibration_mode          TEXT,
    calibration_p1_x          REAL,
    calibration_p1_y          REAL,
    calibration_p2_x          REAL,
    calibration_p2_y          REAL,
    calibration_real_length_mm INTEGER,
    mm_per_px                 REAL,

    annotation_json           TEXT    NOT NULL DEFAULT '{"nodes":[],"walls":[],"openings":[]}',
    revision                  INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_projects_updated_at
    ON projects (updated_at);

CREATE TABLE IF NOT EXISTS project_revisions (
    id                          INTEGER PRIMARY KEY AUTOINCREMENT,
    project_id                  TEXT    NOT NULL,
    revision                    INTEGER NOT NULL,
    source                      TEXT    NOT NULL DEFAULT 'save',
    note                        TEXT,
    annotation_json             TEXT    NOT NULL,
    calibration_mode            TEXT,
    calibration_p1_x            REAL,
    calibration_p1_y            REAL,
    calibration_p2_x            REAL,
    calibration_p2_y            REAL,
    calibration_real_length_mm  INTEGER,
    mm_per_px                   REAL,
    created_at                  INTEGER NOT NULL,
    FOREIGN KEY (project_id) REFERENCES projects (id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_project_revisions_project
    ON project_revisions (project_id, revision);
