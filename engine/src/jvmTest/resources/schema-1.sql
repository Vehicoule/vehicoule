-- On open: foreign_keys = ON, journal_mode = WAL, synchronous = NORMAL, busy_timeout = 5000.
-- An item has a row once the user did something with it. What plugins show never creates one.

-- THE LIBRARY (in the backup) ------------------------------------------------------------------

-- What an item is. Refreshed from tags or plugins at any time.
CREATE TABLE item (
    pk           INTEGER PRIMARY KEY,              -- this device only: links the search index
    id           TEXT    NOT NULL UNIQUE,
    universe     TEXT    NOT NULL,                 -- music | video | books
    kind         TEXT    NOT NULL,
    section      TEXT,                             -- anime | comic | manga
    title        TEXT    NOT NULL,
    sort_title   TEXT    NOT NULL,                 -- lower case, no accents
    parent_id    TEXT    REFERENCES item(id) ON DELETE SET NULL,
    parent_title TEXT,
    number       INTEGER,
    group_number INTEGER,
    count        INTEGER,
    year         INTEGER,
    duration_ms  INTEGER,
    explicit     INTEGER,                          -- NULL: unknown
    cover        TEXT,                             -- https address, or a name in our own folder
    cover_small  TEXT
);
CREATE INDEX item_parent ON item(parent_id, group_number, number) WHERE parent_id IS NOT NULL;

CREATE TABLE creator (
    item_id   TEXT    NOT NULL REFERENCES item(id) ON DELETE CASCADE,
    position  INTEGER NOT NULL,
    name      TEXT    NOT NULL,
    person_id TEXT    REFERENCES item(id) ON DELETE SET NULL,
    PRIMARY KEY (item_id, position)
) WITHOUT ROWID;
CREATE INDEX creator_person ON creator(person_id) WHERE person_id IS NOT NULL;

CREATE TABLE code (
    item_id TEXT NOT NULL REFERENCES item(id) ON DELETE CASCADE,
    name    TEXT NOT NULL,                         -- isrc | upc | isbn | imdb | tmdb | musicbrainz
    value   TEXT NOT NULL,
    PRIMARY KEY (item_id, name)
) WITHOUT ROWID;
CREATE INDEX code_value ON code(name, value);

-- What the user did. Its own table, so that refreshing an item cannot touch it.
CREATE TABLE mark (
    item_id        TEXT PRIMARY KEY NOT NULL REFERENCES item(id) ON DELETE CASCADE,
    saved_at_ms    INTEGER,
    liked_at_ms    INTEGER,                        -- on a person: followed
    finished_at_ms INTEGER
) WITHOUT ROWID;

CREATE TABLE progress (
    item_id       TEXT    PRIMARY KEY NOT NULL REFERENCES item(id) ON DELETE CASCADE,
    position_ms   INTEGER,                         -- sound and video
    place         TEXT,                            -- books: a place that survives a new font size
    fraction      REAL    NOT NULL,
    updated_at_ms INTEGER NOT NULL
) WITHOUT ROWID;

CREATE TABLE play (
    id            INTEGER PRIMARY KEY,
    item_id       TEXT    NOT NULL REFERENCES item(id) ON DELETE CASCADE,
    started_at_ms INTEGER NOT NULL,
    played_ms     INTEGER NOT NULL,
    UNIQUE (started_at_ms, item_id)                -- restoring twice adds nothing
);
CREATE INDEX play_item ON play(item_id);

CREATE TABLE user_list (
    id            TEXT    PRIMARY KEY NOT NULL,
    universe      TEXT    NOT NULL,
    title         TEXT    NOT NULL,
    created_at_ms INTEGER NOT NULL,
    updated_at_ms INTEGER NOT NULL
);
-- One id per place: the same track can be there twice, and each copy moves on its own.
CREATE TABLE user_list_entry (
    id          TEXT    PRIMARY KEY NOT NULL,
    list_id     TEXT    NOT NULL REFERENCES user_list(id) ON DELETE CASCADE,
    item_id     TEXT    NOT NULL REFERENCES item(id) ON DELETE CASCADE,
    position    INTEGER NOT NULL,
    added_at_ms INTEGER NOT NULL
);
CREATE INDEX user_list_entry_order ON user_list_entry(list_id, position);
CREATE INDEX user_list_entry_item  ON user_list_entry(item_id);

-- WHERE TO OPEN AN ITEM --------------------------------------------------------------------------

-- No link to the plugin table: removing a plugin keeps the library.
CREATE TABLE source (
    plugin_id   TEXT NOT NULL,
    external_id TEXT NOT NULL,
    item_id     TEXT NOT NULL REFERENCES item(id) ON DELETE CASCADE,
    decided_by  TEXT NOT NULL,                     -- origin | match | user
    PRIMARY KEY (plugin_id, external_id)
) WITHOUT ROWID;
CREATE INDEX source_item ON source(item_id);

-- Matches that are not settled, so that nothing is searched or asked twice.
CREATE TABLE unmatched (
    item_id       TEXT    NOT NULL REFERENCES item(id) ON DELETE CASCADE,
    plugin_id     TEXT    NOT NULL,
    choices       TEXT,                            -- JSON when doubtful, NULL when nothing was found
    refused       INTEGER NOT NULL DEFAULT 0,      -- the user said none of them
    checked_at_ms INTEGER NOT NULL,
    PRIMARY KEY (item_id, plugin_id)
) WITHOUT ROWID;

CREATE TABLE folder (
    location TEXT PRIMARY KEY NOT NULL,
    name     TEXT NOT NULL,
    problem  TEXT                                  -- NULL | access_lost | failed
);
CREATE TABLE file (
    location       TEXT    PRIMARY KEY NOT NULL,
    folder         TEXT    REFERENCES folder(location) ON DELETE SET NULL, -- NULL: removed, kept to know the song again
    item_id        TEXT    NOT NULL REFERENCES item(id) ON DELETE CASCADE,
    bytes          INTEGER NOT NULL,
    modified_at_ms INTEGER NOT NULL,
    missing        INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX file_item   ON file(item_id);
CREATE INDEX file_folder ON file(folder);
-- The albums and artists that a scan made, so that the next file finds them.
CREATE TABLE folder_item (
    key     TEXT PRIMARY KEY NOT NULL,
    item_id TEXT NOT NULL REFERENCES item(id) ON DELETE CASCADE
) WITHOUT ROWID;
CREATE INDEX folder_item_item ON folder_item(item_id);

CREATE TABLE download (
    item_id       TEXT    PRIMARY KEY NOT NULL REFERENCES item(id) ON DELETE RESTRICT, -- the files go first
    status        TEXT    NOT NULL,                -- waiting | running | paused | done | failed
    problem       TEXT,
    updated_at_ms INTEGER NOT NULL
);
-- Several when picture and sound, subtitles or pages are apart. The address is never written: it is asked again.
CREATE TABLE download_file (
    item_id  TEXT    NOT NULL REFERENCES download(item_id) ON DELETE CASCADE,
    position INTEGER NOT NULL,
    name     TEXT    NOT NULL UNIQUE,
    role     TEXT    NOT NULL,
    mime     TEXT    NOT NULL,
    language TEXT,
    label    TEXT,
    etag     TEXT,                                 -- resume only if it is still the same
    bytes    INTEGER,
    sha256   TEXT,                                 -- written before the final rename
    PRIMARY KEY (item_id, position)
) WITHOUT ROWID;
-- Why a file is kept: the track, an album, a list. None left: the file can go.
CREATE TABLE download_reason (
    item_id  TEXT NOT NULL REFERENCES download(item_id) ON DELETE CASCADE,
    owner_id TEXT NOT NULL,
    PRIMARY KEY (item_id, owner_id)
) WITHOUT ROWID;

-- THIS DEVICE ------------------------------------------------------------------------------------

-- The position is saved often and the queue rarely: two tables, so that saving it writes one row.
CREATE TABLE session (
    one           INTEGER PRIMARY KEY CHECK (one = 1),
    entry_id      TEXT,
    position_ms   INTEGER NOT NULL,
    ended         INTEGER NOT NULL,                -- starts again from zero
    shuffled      INTEGER NOT NULL,
    repeat        TEXT    NOT NULL                 -- off | all | one
);
CREATE TABLE queue_entry (
    id                TEXT    PRIMARY KEY NOT NULL,
    item_id           TEXT    NOT NULL REFERENCES item(id) ON DELETE CASCADE,
    position          INTEGER NOT NULL,
    original_position INTEGER NOT NULL             -- the order without shuffle
);
CREATE INDEX queue_entry_item ON queue_entry(item_id);

CREATE TABLE catalogue (
    url        TEXT PRIMARY KEY NOT NULL,
    name       TEXT NOT NULL,
    public_key TEXT NOT NULL                       -- remembered when it was added
);
CREATE TABLE plugin (
    id        TEXT    PRIMARY KEY NOT NULL,
    version   INTEGER NOT NULL,                    -- the one in use
    catalogue TEXT,                                -- NULL: from a file
    hosts     TEXT    NOT NULL,                    -- JSON: those the user accepted
    enabled   INTEGER NOT NULL,
    position  INTEGER NOT NULL
);
-- The one in use and the one before, code included: going back is changing one number.
CREATE TABLE plugin_version (
    plugin_id TEXT    NOT NULL REFERENCES plugin(id) ON DELETE CASCADE,
    version   INTEGER NOT NULL,
    manifest  TEXT    NOT NULL,
    code      BLOB    NOT NULL,
    sha256    TEXT    NOT NULL,
    PRIMARY KEY (plugin_id, version)
);

CREATE TABLE setting (
    name  TEXT PRIMARY KEY NOT NULL,
    value TEXT NOT NULL
) WITHOUT ROWID;

-- CAN BE ERASED AT ANY TIME ----------------------------------------------------------------------

CREATE TABLE lyrics (
    item_id       TEXT    PRIMARY KEY NOT NULL REFERENCES item(id) ON DELETE CASCADE,
    synced        TEXT,
    plain         TEXT,
    instrumental  INTEGER NOT NULL DEFAULT 0,
    fetched_at_ms INTEGER NOT NULL                 -- all empty: looked for, not found
);
CREATE TABLE page (
    plugin_id     TEXT    NOT NULL,
    place         TEXT    NOT NULL,                -- home, explore, a category, an item. Never a file address
    content       TEXT    NOT NULL,
    expires_at_ms INTEGER NOT NULL,
    PRIMARY KEY (plugin_id, place)
);

CREATE VIRTUAL TABLE item_search USING fts5(
    title, parent, creators, tokenize = 'unicode61 remove_diacritics 2', prefix = '2 3'
);  -- its rowid is item.pk, written with the item
CREATE TRIGGER item_search_delete AFTER DELETE ON item BEGIN
    DELETE FROM item_search WHERE rowid = old.pk;
END;
