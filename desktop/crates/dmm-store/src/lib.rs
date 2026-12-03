//! SQLite 保存。モバイル版 `financeDatabase.ts` と同じスキーマ（`finance_snapshot` + `finance_transactions`、`user_version = 1`）。
//! 取引は 1 行 1 JSON、それ以外は 1 件の JSON(スナップショット)に保存するので、モバイルのファイルをそのまま開ける。
use dmm_core::ledgers::{account_map, get_ledgers, transaction_ledger};
use dmm_core::state::parse_state;
use dmm_core::{CoreError, FinanceState, Transaction};
use rusqlite::{params, Connection, OptionalExtension};
use serde_json::Value;
use std::collections::HashMap;
use std::path::Path;
use thiserror::Error;

#[derive(Debug, Error)]
pub enum StoreError {
    #[error("保存されている家計データを読み取れません。")]
    Corrupt,
    #[error("このバージョンの家計データを開けません。")]
    Unsupported,
    #[error("データベースエラー: {0}")]
    Db(#[from] rusqlite::Error),
    #[error(transparent)]
    Core(#[from] CoreError),
    #[error("JSON エラー: {0}")]
    Json(#[from] serde_json::Error),
}
pub type Result<T> = std::result::Result<T, StoreError>;

const SCHEMA: &str = "
CREATE TABLE IF NOT EXISTS finance_snapshot (singleton INTEGER PRIMARY KEY CHECK (singleton = 1), data TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS finance_transactions (
  id TEXT PRIMARY KEY, date TEXT NOT NULL, ledger_id TEXT NOT NULL, account_id TEXT NOT NULL,
  destination_id TEXT, position REAL NOT NULL, data TEXT NOT NULL);
CREATE INDEX IF NOT EXISTS finance_tx_date ON finance_transactions(date DESC, position);
CREATE INDEX IF NOT EXISTS finance_tx_ledger ON finance_transactions(ledger_id, date DESC, position);
CREATE INDEX IF NOT EXISTS finance_tx_source ON finance_transactions(account_id, date DESC, position);
CREATE INDEX IF NOT EXISTS finance_tx_destination ON finance_transactions(destination_id, date DESC, position);
";

/// 保存順(position)を、既存の行を書き換えずに維持する。順序が崩れていたら連番に振り直す。
pub fn transaction_positions(ids: &[&str], entries: &HashMap<String, f64>) -> Vec<f64> {
    let renumber = || (0..ids.len()).map(|i| i as f64).collect::<Vec<_>>();
    let mut positions: Vec<f64> = Vec::with_capacity(ids.len());
    let mut left = f64::NEG_INFINITY;
    let mut start = 0usize;
    for i in 0..=ids.len() {
        let right = if i == ids.len() { f64::INFINITY } else { match entries.get(ids[i]) { Some(p) => *p, None => continue } };
        if right <= left { return renumber(); }
        let count = i - start;
        for offset in 0..count {
            let o = offset as f64;
            let c = count as f64;
            let p = if left == f64::NEG_INFINITY {
                if right == f64::INFINITY { o } else { right - c + o }
            } else if right == f64::INFINITY { left + o + 1.0 } else { left + (right - left) * (o + 1.0) / (c + 1.0) };
            if p >= right || positions.last().is_some_and(|l| p <= *l) { return renumber(); }
            positions.push(p);
        }
        if right != f64::INFINITY { positions.push(right); }
        left = right;
        start = i + 1;
    }
    positions
}

pub struct Store {
    conn: Connection,
    /// id -> (position, 保存済み JSON, 元帳 ID)
    saved: HashMap<String, (f64, String, String)>,
    metadata: Option<String>,
}

impl Store {
    pub fn open(path: &Path) -> Result<Self> {
        if let Some(dir) = path.parent() { let _ = std::fs::create_dir_all(dir); }
        Self::from_connection(Connection::open(path)?)
    }

    pub fn open_in_memory() -> Result<Self> {
        Self::from_connection(Connection::open_in_memory()?)
    }

    fn from_connection(conn: Connection) -> Result<Self> {
        conn.execute_batch("PRAGMA journal_mode = WAL; PRAGMA synchronous = NORMAL;")?;
        let version: i64 = conn.query_row("PRAGMA user_version", [], |r| r.get(0))?;
        if version == 0 {
            let other: Option<String> = conn.query_row(
                "SELECT name FROM sqlite_master WHERE name NOT GLOB 'sqlite_*' AND name <> 'android_metadata' LIMIT 1", [], |r| r.get(0)).optional()?;
            if other.is_some() { return Err(StoreError::Unsupported); }
            conn.execute_batch(SCHEMA)?;
            conn.execute_batch("PRAGMA user_version = 1")?;
        } else if version != 1 {
            return Err(StoreError::Unsupported);
        }
        Ok(Store { conn, saved: HashMap::new(), metadata: None })
    }

    /// 保存されている家計データを読む。まだ何もなければ None。
    pub fn load(&mut self) -> Result<Option<FinanceState>> {
        let records: Vec<(i64, String)> = {
            let mut st = self.conn.prepare("SELECT singleton, data FROM finance_snapshot LIMIT 2")?;
            let rows = st.query_map([], |r| Ok((r.get(0)?, r.get(1)?)))?;
            rows.collect::<std::result::Result<_, _>>()?
        };
        self.saved.clear();
        self.metadata = None;
        if records.is_empty() {
            let any: Option<i64> = self.conn.query_row("SELECT 1 FROM finance_transactions LIMIT 1", [], |r| r.get(0)).optional()?;
            return if any.is_some() { Err(StoreError::Corrupt) } else { Ok(None) };
        }
        if records.len() != 1 || records[0].0 != 1 { return Err(StoreError::Corrupt); }
        let metadata = records[0].1.clone();
        let mut meta: Value = serde_json::from_str(&metadata).map_err(|_| StoreError::Corrupt)?;
        let obj = meta.as_object_mut().ok_or(StoreError::Corrupt)?;
        if obj.contains_key("transactions") { return Err(StoreError::Corrupt); }
        let mut rows_out: Vec<(String, f64, String, String)> = Vec::new();
        {
            let mut st = self.conn.prepare("SELECT id, position, ledger_id, data FROM finance_transactions ORDER BY position")?;
            let rows = st.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, f64>(1)?, r.get::<_, String>(2)?, r.get::<_, String>(3)?)))?;
            for r in rows { rows_out.push(r?); }
        }
        let mut txs = Vec::with_capacity(rows_out.len());
        for (id, _, _, data) in &rows_out {
            let v: Value = serde_json::from_str(data).map_err(|_| StoreError::Corrupt)?;
            let tx: Transaction = serde_json::from_value(v).map_err(|_| StoreError::Corrupt)?;
            if &tx.id != id { return Err(StoreError::Corrupt); }
            txs.push(tx);
        }
        obj.insert("transactions".into(), Value::Array(vec![]));
        let mut state = parse_state(meta)?;
        state.transactions = txs;
        for (id, pos, ledger, data) in rows_out { self.saved.insert(id, (pos, data, ledger)); }
        self.metadata = Some(metadata);
        Ok(Some(state))
    }

    /// 変更があった行だけを書き込む（1 トランザクション）。
    pub fn save(&mut self, state: &FinanceState) -> Result<()> {
        let mut rest = serde_json::to_value(state)?;
        let obj = rest.as_object_mut().ok_or(StoreError::Corrupt)?;
        obj.remove("transactions");
        let metadata = serde_json::to_string(&rest)?;

        let ledgers = get_ledgers(state);
        let accounts = account_map(state);
        let known: HashMap<String, f64> = self.saved.iter().map(|(k, v)| (k.clone(), v.0)).collect();
        let ids: Vec<&str> = state.transactions.iter().map(|t| t.id.as_str()).collect();
        let positions = transaction_positions(&ids, &known);

        let mut next: HashMap<String, (f64, String, String)> = HashMap::with_capacity(ids.len());
        let mut changed: Vec<(&Transaction, f64, String, String)> = Vec::new();
        for (tx, pos) in state.transactions.iter().zip(positions) {
            if next.contains_key(&tx.id) { return Err(CoreError::Invalid("取引IDが重複しています。".into()).into()); }
            let json = serde_json::to_string(tx)?;
            let ledger = transaction_ledger(tx, &accounts, &ledgers).id.clone();
            let same = self.saved.get(&tx.id).is_some_and(|(p, j, l)| *p == pos && *j == json && *l == ledger);
            next.insert(tx.id.clone(), (pos, json.clone(), ledger.clone()));
            if !same { changed.push((tx, pos, json, ledger)); }
        }
        let tx = self.conn.transaction()?;
        if self.metadata.as_deref() != Some(&metadata) {
            tx.execute("INSERT INTO finance_snapshot VALUES (1, ?1) ON CONFLICT(singleton) DO UPDATE SET data = excluded.data", params![metadata])?;
        }
        for id in self.saved.keys().filter(|id| !next.contains_key(*id)) {
            tx.execute("DELETE FROM finance_transactions WHERE id = ?1", params![id])?;
        }
        {
            let mut st = tx.prepare_cached("INSERT INTO finance_transactions VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
                ON CONFLICT(id) DO UPDATE SET date = excluded.date, ledger_id = excluded.ledger_id, account_id = excluded.account_id,
                destination_id = excluded.destination_id, position = excluded.position, data = excluded.data")?;
            for (t, pos, json, ledger) in &changed {
                st.execute(params![t.id, t.date, ledger, t.account_id, t.to_account_id, pos, json])?;
            }
        }
        tx.commit()?;
        self.saved = next;
        self.metadata = Some(metadata);
        Ok(())
    }

    /// バックアップからの復元など、全体を置き換える。
    pub fn replace(&mut self, state: &FinanceState) -> Result<()> {
        self.conn.execute("DELETE FROM finance_transactions", [])?;
        self.conn.execute("DELETE FROM finance_snapshot", [])?;
        self.saved.clear();
        self.metadata = None;
        self.save(state)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use dmm_core::sample::sample_state;

    #[test]
    fn roundtrip_and_incremental() {
        let mut store = Store::open_in_memory().unwrap();
        assert!(store.load().unwrap().is_none());
        let mut s = sample_state("2026-12");
        store.save(&s).unwrap();
        let loaded = store.load().unwrap().unwrap();
        assert_eq!(loaded.transactions, s.transactions);
        assert_eq!(loaded.accounts.len(), s.accounts.len());
        let id = dmm_core::ops::add_transaction(&mut s, dmm_core::Transaction::new(dmm_core::TransactionType::Expense, 500.0, "2026-12-03", "food", "acc_wallet", "テスト"));
        store.save(&s).unwrap();
        let loaded = store.load().unwrap().unwrap();
        assert_eq!(loaded.transactions[0].id, id);
        assert_eq!(loaded.transactions.len(), s.transactions.len());
        dmm_core::ops::delete_transaction(&mut s, &id);
        store.save(&s).unwrap();
        assert_eq!(store.load().unwrap().unwrap().transactions, s.transactions);
    }

    #[test]
    fn positions_keep_order() {
        let mut known = HashMap::new();
        known.insert("a".to_string(), 0.0);
        known.insert("b".to_string(), 1.0);
        let p = transaction_positions(&["n", "a", "b"], &known);
        assert!(p[0] < 0.0 && p[1] == 0.0 && p[2] == 1.0);
        let p = transaction_positions(&["a", "n", "b"], &known);
        assert!(p[1] > 0.0 && p[1] < 1.0);
    }
}
