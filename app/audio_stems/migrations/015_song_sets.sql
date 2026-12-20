BEGIN IMMEDIATE;

-- Claims this version first, under the write lock: a second process applying it fails here, before any change.
INSERT INTO schema_migrations(version, applied_at)
VALUES (15, strftime('%Y-%m-%dT%H:%M:%f+00:00', 'now'));

-- Sets of songs (version 31), e.g. a rehearsal or a band: a name and an ordered list of projects. A project can be
-- in several sets; deleting a set leaves its projects, deleting a project takes it out of every set.
CREATE TABLE song_sets (
    id TEXT PRIMARY KEY,
    owner_id TEXT NOT NULL,
    name TEXT NOT NULL,
    created_at TEXT NOT NULL
);

CREATE TABLE song_set_items (
    set_id TEXT NOT NULL REFERENCES song_sets(id) ON DELETE CASCADE,
    project_id TEXT NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    position INTEGER NOT NULL,
    PRIMARY KEY (set_id, project_id)
);

PRAGMA user_version = 15;
COMMIT;
