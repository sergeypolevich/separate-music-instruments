BEGIN IMMEDIATE;

-- Claims this version first, under the write lock: a second process applying it fails here, before any change.
INSERT INTO schema_migrations(version, applied_at)
VALUES (16, strftime('%Y-%m-%dT%H:%M:%f+00:00', 'now'));

-- Practice time (version 33): seconds a song played, and of those recorded, per local day and project; and the
-- numbers of each judged take. The song's title is kept with them: they stay when the project is deleted.
CREATE TABLE practice_days (
    day TEXT NOT NULL,
    project_id TEXT NOT NULL,
    title TEXT NOT NULL,
    playing_seconds REAL NOT NULL DEFAULT 0,
    recording_seconds REAL NOT NULL DEFAULT 0,
    PRIMARY KEY (day, project_id)
);

CREATE TABLE practice_takes (
    project_id TEXT NOT NULL,
    at TEXT NOT NULL,
    day TEXT NOT NULL,
    title TEXT NOT NULL,
    part TEXT NOT NULL,
    on_time REAL,
    right_notes REAL,
    all_played REAL,
    PRIMARY KEY (project_id, at)
);

PRAGMA user_version = 16;
COMMIT;
