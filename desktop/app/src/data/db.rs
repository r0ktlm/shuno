//! SQLite persistence with WAL mode, foreign keys, numbered migrations,
//! Unicode NFC search, 30-day soft delete, and import queue.

use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};

use rusqlite::{Connection, OptionalExtension, params};
use serde::{Deserialize, Serialize};
use unicode_normalization::UnicodeNormalization;

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct StoredWord {
    pub text: String,
    pub start_ms: u32,
    pub end_ms: u32,
    pub lang: String,
    pub side: String, // "me" | "other" | "none"
    pub no_space_before: bool,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct StoredParagraph {
    pub id: i64,
    pub transcript_id: i64,
    pub idx: i64,
    pub start_ms: u32,
    pub end_ms: u32,
    pub side: String,
    pub speaker: Option<String>,
    pub text: String,
    pub words: Vec<StoredWord>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct TranscriptSummary {
    pub id: i64,
    pub title: String,
    pub preview: String,
    pub created_at: i64,
    pub duration_ms: u32,
    pub source_kind: String, // "recording" | "file" | "dictation"
    pub speaker_count: u32,
    pub mic_path: Option<String>,
    pub computer_path: Option<String>,
    pub deleted_at: Option<i64>,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct SearchHit {
    pub transcript_id: i64,
    pub title: String,
    pub created_at: i64,
    pub start_ms: u32,
    pub snippet: String,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Bookmark {
    pub id: i64,
    pub transcript_id: i64,
    pub time_ms: u32,
    pub note: String,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct ReplacementRule {
    pub id: i64,
    pub heard: String,
    pub write_as: String,
}

pub struct Database {
    conn: Connection,
}

pub fn now_unix_secs() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

impl Database {
    pub fn open(path: &Path) -> Result<Self, String> {
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent).map_err(|e| format!("create db dir: {e}"))?;
        }
        let conn = Connection::open(path).map_err(|e| format!("open sqlite: {e}"))?;
        Self::configure_and_migrate(conn)
    }

    pub fn open_in_memory() -> Result<Self, String> {
        let conn = Connection::open_in_memory().map_err(|e| format!("open mem sqlite: {e}"))?;
        Self::configure_and_migrate(conn)
    }

    fn configure_and_migrate(conn: Connection) -> Result<Self, String> {
        conn.execute_batch(
            "PRAGMA journal_mode = WAL;
             PRAGMA foreign_keys = ON;
             PRAGMA synchronous = NORMAL;",
        )
        .map_err(|e| format!("sqlite pragmas: {e}"))?;

        let version: i64 = conn
            .pragma_query_value(None, "user_version", |row| row.get(0))
            .map_err(|e| format!("read user_version: {e}"))?;

        if version < 1 {
            conn.execute_batch(
                "CREATE TABLE IF NOT EXISTS transcripts (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    title TEXT NOT NULL,
                    preview TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    duration_ms INTEGER NOT NULL DEFAULT 0,
                    source_kind TEXT NOT NULL DEFAULT 'recording',
                    speaker_count INTEGER NOT NULL DEFAULT 1,
                    mic_path TEXT,
                    computer_path TEXT,
                    deleted_at INTEGER
                );
                CREATE TABLE IF NOT EXISTS paragraphs (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    transcript_id INTEGER NOT NULL REFERENCES transcripts(id) ON DELETE CASCADE,
                    idx INTEGER NOT NULL,
                    start_ms INTEGER NOT NULL,
                    end_ms INTEGER NOT NULL,
                    side TEXT NOT NULL DEFAULT 'none',
                    speaker TEXT,
                    text TEXT NOT NULL,
                    words_json TEXT NOT NULL
                );
                CREATE INDEX IF NOT EXISTS idx_paragraphs_tx ON paragraphs(transcript_id, idx);
                CREATE TABLE IF NOT EXISTS bookmarks (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    transcript_id INTEGER NOT NULL REFERENCES transcripts(id) ON DELETE CASCADE,
                    time_ms INTEGER NOT NULL,
                    note TEXT NOT NULL DEFAULT ''
                );
                CREATE TABLE IF NOT EXISTS my_words (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    word TEXT NOT NULL UNIQUE
                );
                CREATE TABLE IF NOT EXISTS replacements (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    heard TEXT NOT NULL,
                    write_as TEXT NOT NULL
                );
                CREATE TABLE IF NOT EXISTS import_queue (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    file_path TEXT NOT NULL,
                    lang_mode TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'pending',
                    created_at INTEGER NOT NULL
                );
                PRAGMA user_version = 1;",
            )
            .map_err(|e| format!("migration v1: {e}"))?;
        }

        Ok(Self { conn })
    }

    /// Save a complete transcript and all its paragraphs in a single transaction.
    #[allow(clippy::too_many_arguments)]
    pub fn save_transcript(
        &mut self,
        title: &str,
        duration_ms: u32,
        source_kind: &str,
        mic_path: Option<&str>,
        computer_path: Option<&str>,
        paragraphs: &[StoredParagraph],
    ) -> Result<i64, String> {
        let preview = paragraphs
            .first()
            .map(|p| p.text.chars().take(160).collect::<String>())
            .unwrap_or_default();
        let mut sides = std::collections::HashSet::new();
        for p in paragraphs {
            if p.side != "none" {
                sides.insert(p.side.as_str());
            }
        }
        let speaker_count = sides.len().max(1) as u32;
        let now = now_unix_secs();

        let tx = self
            .conn
            .transaction()
            .map_err(|e| format!("begin tx: {e}"))?;
        tx.execute(
            "INSERT INTO transcripts (title, preview, created_at, duration_ms, source_kind, speaker_count, mic_path, computer_path)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
            params![
                title,
                preview,
                now,
                duration_ms,
                source_kind,
                speaker_count,
                mic_path,
                computer_path,
            ],
        )
        .map_err(|e| format!("insert transcript: {e}"))?;
        let tx_id = tx.last_insert_rowid();

        for (i, p) in paragraphs.iter().enumerate() {
            let words_json =
                serde_json::to_string(&p.words).map_err(|e| format!("words json: {e}"))?;
            tx.execute(
                "INSERT INTO paragraphs (transcript_id, idx, start_ms, end_ms, side, speaker, text, words_json)
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
                params![
                    tx_id,
                    i as i64,
                    p.start_ms,
                    p.end_ms,
                    p.side,
                    p.speaker,
                    p.text,
                    words_json,
                ],
            )
            .map_err(|e| format!("insert paragraph: {e}"))?;
        }

        tx.commit().map_err(|e| format!("commit transcript: {e}"))?;
        Ok(tx_id)
    }

    pub fn list_transcripts(&self, include_deleted: bool) -> Result<Vec<TranscriptSummary>, String> {
        let sql = if include_deleted {
            "SELECT id, title, preview, created_at, duration_ms, source_kind, speaker_count, mic_path, computer_path, deleted_at
             FROM transcripts WHERE deleted_at IS NOT NULL ORDER BY deleted_at DESC"
        } else {
            "SELECT id, title, preview, created_at, duration_ms, source_kind, speaker_count, mic_path, computer_path, deleted_at
             FROM transcripts WHERE deleted_at IS NULL ORDER BY created_at DESC"
        };
        let mut stmt = self.conn.prepare(sql).map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([], |row| {
                Ok(TranscriptSummary {
                    id: row.get(0)?,
                    title: row.get(1)?,
                    preview: row.get(2)?,
                    created_at: row.get(3)?,
                    duration_ms: row.get(4)?,
                    source_kind: row.get(5)?,
                    speaker_count: row.get(6)?,
                    mic_path: row.get(7)?,
                    computer_path: row.get(8)?,
                    deleted_at: row.get(9)?,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r.map_err(|e| e.to_string())?);
        }
        Ok(out)
    }

    pub fn get_paragraphs(&self, transcript_id: i64) -> Result<Vec<StoredParagraph>, String> {
        let mut stmt = self
            .conn
            .prepare(
                "SELECT id, transcript_id, idx, start_ms, end_ms, side, speaker, text, words_json
                 FROM paragraphs WHERE transcript_id = ?1 ORDER BY idx ASC",
            )
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([transcript_id], |row| {
                let words_json: String = row.get(8)?;
                let words: Vec<StoredWord> =
                    serde_json::from_str(&words_json).unwrap_or_default();
                Ok(StoredParagraph {
                    id: row.get(0)?,
                    transcript_id: row.get(1)?,
                    idx: row.get(2)?,
                    start_ms: row.get(3)?,
                    end_ms: row.get(4)?,
                    side: row.get(5)?,
                    speaker: row.get(6)?,
                    text: row.get(7)?,
                    words,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r.map_err(|e| e.to_string())?);
        }
        Ok(out)
    }

    pub fn update_paragraph_text(
        &self,
        paragraph_id: i64,
        new_text: &str,
        new_words: &[StoredWord],
    ) -> Result<(), String> {
        let words_json =
            serde_json::to_string(new_words).map_err(|e| format!("words json: {e}"))?;
        self.conn
            .execute(
                "UPDATE paragraphs SET text = ?1, words_json = ?2 WHERE id = ?3",
                params![new_text, words_json, paragraph_id],
            )
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn rename_transcript(&self, id: i64, new_title: &str) -> Result<(), String> {
        let trimmed = new_title.trim();
        if trimmed.is_empty() {
            return Ok(());
        }
        self.conn
            .execute(
                "UPDATE transcripts SET title = ?1 WHERE id = ?2",
                params![trimmed, id],
            )
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn set_speaker(
        &self,
        transcript_id: i64,
        paragraph_id: i64,
        speaker: Option<&str>,
        apply_to_all_other_side: bool,
    ) -> Result<(), String> {
        if apply_to_all_other_side {
            self.conn
                .execute(
                    "UPDATE paragraphs SET speaker = ?1 WHERE transcript_id = ?2 AND side = 'other'",
                    params![speaker, transcript_id],
                )
                .map_err(|e| e.to_string())?;
        } else {
            self.conn
                .execute(
                    "UPDATE paragraphs SET speaker = ?1 WHERE id = ?2",
                    params![speaker, paragraph_id],
                )
                .map_err(|e| e.to_string())?;
        }
        Ok(())
    }

    pub fn soft_delete_transcript(&self, id: i64) -> Result<(), String> {
        self.conn
            .execute(
                "UPDATE transcripts SET deleted_at = ?1 WHERE id = ?2",
                params![now_unix_secs(), id],
            )
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn restore_transcript(&self, id: i64) -> Result<(), String> {
        self.conn
            .execute(
                "UPDATE transcripts SET deleted_at = NULL WHERE id = ?1",
                params![id],
            )
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn purge_expired_deleted(&self) -> Result<usize, String> {
        let cutoff = now_unix_secs() - 30 * 24 * 3600;
        self.conn
            .execute(
                "DELETE FROM transcripts WHERE deleted_at IS NOT NULL AND deleted_at < ?1",
                params![cutoff],
            )
            .map_err(|e| e.to_string())
    }

    /// Unicode NFC search across titles and paragraph text.
    pub fn search(&self, query: &str) -> Result<Vec<SearchHit>, String> {
        let q: String = query.nfc().collect::<String>().to_lowercase();
        if q.trim().is_empty() {
            return Ok(Vec::new());
        }
        let mut stmt = self
            .conn
            .prepare(
                "SELECT t.id, t.title, t.created_at, p.start_ms, p.text
                 FROM transcripts t
                 JOIN paragraphs p ON p.transcript_id = t.id
                 WHERE t.deleted_at IS NULL
                 ORDER BY t.created_at DESC, p.idx ASC",
            )
            .map_err(|e| e.to_string())?;
        let mut hits = Vec::new();
        let rows = stmt
            .query_map([], |row| {
                Ok((
                    row.get::<_, i64>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, i64>(2)?,
                    row.get::<_, u32>(3)?,
                    row.get::<_, String>(4)?,
                ))
            })
            .map_err(|e| e.to_string())?;
        for r in rows {
            let (id, title, created_at, start_ms, text) = r.map_err(|e| e.to_string())?;
            let norm_title: String = title.nfc().collect::<String>().to_lowercase();
            let norm_text: String = text.nfc().collect::<String>().to_lowercase();
            if norm_text.contains(&q) || norm_title.contains(&q) {
                hits.push(SearchHit {
                    transcript_id: id,
                    title,
                    created_at,
                    start_ms,
                    snippet: text,
                });
            }
        }
        Ok(hits)
    }

    pub fn add_bookmark(&self, transcript_id: i64, time_ms: u32, note: &str) -> Result<i64, String> {
        self.conn
            .execute(
                "INSERT INTO bookmarks (transcript_id, time_ms, note) VALUES (?1, ?2, ?3)",
                params![transcript_id, time_ms, note],
            )
            .map_err(|e| e.to_string())?;
        Ok(self.conn.last_insert_rowid())
    }

    pub fn list_bookmarks(&self, transcript_id: i64) -> Result<Vec<Bookmark>, String> {
        let mut stmt = self
            .conn
            .prepare("SELECT id, transcript_id, time_ms, note FROM bookmarks WHERE transcript_id = ?1 ORDER BY time_ms ASC")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([transcript_id], |r| {
                Ok(Bookmark {
                    id: r.get(0)?,
                    transcript_id: r.get(1)?,
                    time_ms: r.get(2)?,
                    note: r.get(3)?,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r.map_err(|e| e.to_string())?);
        }
        Ok(out)
    }

    pub fn add_my_word(&self, word: &str) -> Result<(), String> {
        let trimmed = word.trim();
        if trimmed.is_empty() {
            return Ok(());
        }
        self.conn
            .execute(
                "INSERT OR IGNORE INTO my_words (word) VALUES (?1)",
                params![trimmed],
            )
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn remove_my_word(&self, word: &str) -> Result<(), String> {
        self.conn
            .execute("DELETE FROM my_words WHERE word = ?1", params![word])
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn list_my_words(&self) -> Result<Vec<String>, String> {
        let mut stmt = self
            .conn
            .prepare("SELECT word FROM my_words ORDER BY id DESC")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([], |r| r.get::<_, String>(0))
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r.map_err(|e| e.to_string())?);
        }
        Ok(out)
    }

    pub fn add_replacement(&self, heard: &str, write_as: &str) -> Result<i64, String> {
        self.conn
            .execute(
                "INSERT INTO replacements (heard, write_as) VALUES (?1, ?2)",
                params![heard.trim(), write_as.trim()],
            )
            .map_err(|e| e.to_string())?;
        Ok(self.conn.last_insert_rowid())
    }

    pub fn remove_replacement(&self, id: i64) -> Result<(), String> {
        self.conn
            .execute("DELETE FROM replacements WHERE id = ?1", params![id])
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn list_replacements(&self) -> Result<Vec<ReplacementRule>, String> {
        let mut stmt = self
            .conn
            .prepare("SELECT id, heard, write_as FROM replacements ORDER BY id DESC")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([], |r| {
                Ok(ReplacementRule {
                    id: r.get(0)?,
                    heard: r.get(1)?,
                    write_as: r.get(2)?,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r.map_err(|e| e.to_string())?);
        }
        Ok(out)
    }

    pub fn enqueue_import(&self, file_path: &str, lang_mode: &str) -> Result<i64, String> {
        self.conn
            .execute(
                "INSERT INTO import_queue (file_path, lang_mode, status, created_at) VALUES (?1, ?2, 'pending', ?3)",
                params![file_path, lang_mode, now_unix_secs()],
            )
            .map_err(|e| e.to_string())?;
        Ok(self.conn.last_insert_rowid())
    }

    pub fn next_pending_import(&self) -> Result<Option<(i64, String, String)>, String> {
        self.conn
            .query_row(
                "SELECT id, file_path, lang_mode FROM import_queue WHERE status = 'pending' ORDER BY id ASC LIMIT 1",
                [],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
            )
            .optional()
            .map_err(|e| e.to_string())
    }

    pub fn mark_import_done(&self, id: i64, status: &str) -> Result<(), String> {
        self.conn
            .execute(
                "UPDATE import_queue SET status = ?1 WHERE id = ?2",
                params![status, id],
            )
            .map_err(|e| e.to_string())?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn migration_save_search_and_soft_delete() {
        let mut db = Database::open_in_memory().unwrap();
        let para = StoredParagraph {
            id: 0,
            transcript_id: 0,
            idx: 0,
            start_ms: 0,
            end_ms: 2500,
            side: "me".into(),
            speaker: Some("তুমি".into()),
            text: "ডিজাইন প্রায় শেষ। শুধু সেটিংস পাতাটা বাকি।".into(),
            words: vec![],
        };
        let id = db
            .save_transcript("নকশার মিটিং", 2500, "recording", None, None, &[para])
            .unwrap();

        let hits = db.search("সেটিংস").unwrap();
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].transcript_id, id);

        db.soft_delete_transcript(id).unwrap();
        assert!(db.list_transcripts(false).unwrap().is_empty());
        assert_eq!(db.list_transcripts(true).unwrap().len(), 1);

        db.restore_transcript(id).unwrap();
        assert_eq!(db.list_transcripts(false).unwrap().len(), 1);
    }
}
