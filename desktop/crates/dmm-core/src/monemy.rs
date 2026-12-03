//! Monemy の CSV 取り込み（`monemyImport.ts` の移植）。重複判定はモバイル版と同じ指紋で行う。
use crate::error::{CoreError, Result};
use crate::types::*;
use chrono::NaiveDate;
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet};

const HEADER: [&str; 7] = ["日付", "区分", "項目", "収入金額", "支出金額", "内容", "メモ"];
pub const MAX_MONEMY_CHARS: usize = 2_000_000;

fn bad<T>(m: &str) -> Result<T> {
    Err(CoreError::Invalid(m.into()))
}

/// 引用符・カンマ・改行を含む RFC 風 CSV。
fn csv(text: &str) -> Result<Vec<Vec<String>>> {
    if text.chars().count() > MAX_MONEMY_CHARS { return bad("CSVは2MB以下にしてください。"); }
    if text.contains('\u{FFFD}') || text.contains('\0') { return bad("UTF-8のCSVを選択してください。"); }
    let text = text.strip_prefix('\u{FEFF}').unwrap_or(text);
    let chars: Vec<char> = text.chars().collect();
    let (mut rows, mut row, mut field) = (Vec::<Vec<String>>::new(), Vec::<String>::new(), String::new());
    let (mut quoted, mut closed) = (false, false);
    let mut i = 0;
    while i < chars.len() {
        let c = chars[i];
        if quoted {
            if c == '"' {
                if chars.get(i + 1) == Some(&'"') { field.push('"'); i += 1; } else { quoted = false; closed = true; }
            } else { field.push(c); }
        } else if c == ',' {
            row.push(std::mem::take(&mut field)); closed = false;
        } else if c == '\n' || c == '\r' {
            if c == '\r' && chars.get(i + 1) == Some(&'\n') { i += 1; }
            row.push(std::mem::take(&mut field)); closed = false;
            if row.iter().any(|v| !v.is_empty()) { rows.push(std::mem::take(&mut row)); } else { row.clear(); }
        } else if c == '"' && field.is_empty() && !closed {
            quoted = true;
        } else {
            if closed || c == '"' { return bad("CSVの引用符が不正です。"); }
            field.push(c);
        }
        i += 1;
    }
    if quoted { return bad("CSVの引用符が閉じられていません。"); }
    if !field.is_empty() || !row.is_empty() || closed {
        row.push(field);
        if row.iter().any(|v| !v.is_empty()) { rows.push(row); }
    }
    Ok(rows)
}

fn yen(v: &str) -> Result<f64> {
    let (int, frac) = v.split_once('.').map_or((v, None), |(a, b)| (a, Some(b)));
    let ok = !int.is_empty() && int.chars().all(|c| c.is_ascii_digit()) && frac.map_or(true, |f| !f.is_empty() && f.chars().all(|c| c == '0'));
    if !ok { return bad("金額は0以上の整数円のみ対応しています。"); }
    let n: f64 = int.parse().map_err(|_| CoreError::Invalid("金額が安全に扱える範囲を超えています。".into()))?;
    if n > 9_007_199_254_740_991.0 { return bad("金額が安全に扱える範囲を超えています。"); }
    Ok(n)
}

fn sha256(text: &str) -> String {
    Sha256::digest(text.as_bytes()).iter().map(|b| format!("{b:02x}")).collect()
}

#[derive(Debug, Clone, PartialEq)]
pub struct MonemyRow {
    pub fingerprint: String,
    pub category_key: String,
    pub kind: TransactionType,
    pub amount: f64,
    pub date: String,
    pub category: String,
    pub title: String,
    pub memo: String,
}

/// JSON.stringify([date, type, category, amount, title, memo]) と同じ形（指紋の互換性のため）。
fn canonical(date: &str, kind: &str, category: &str, amount: f64, title: &str, memo: &str) -> String {
    let q = |s: &str| serde_json::to_string(s).unwrap_or_default();
    format!("[{},{},{},{},{},{}]", q(date), q(kind), q(category), amount, q(title), q(memo))
}

pub fn parse_monemy_csv(text: &str) -> Result<Vec<MonemyRow>> {
    let all = csv(text)?;
    let Some((header, rows)) = all.split_first() else { return bad("Monemy CSVの列が一致しません。UTF-8のCSVを選択してください。") };
    if header.len() != HEADER.len() || header.iter().zip(HEADER).any(|(a, b)| a.trim() != b) {
        return bad("Monemy CSVの列が一致しません。UTF-8のCSVを選択してください。");
    }
    if rows.is_empty() { return bad("取引がありません。"); }
    if rows.len() > 10_000 { return bad("1回の取り込みは10,000件までです。"); }
    let mut occ: HashMap<String, (String, u32)> = HashMap::new();
    let mut cats: HashMap<String, String> = HashMap::new();
    let mut out = Vec::new();
    for (i, r) in rows.iter().enumerate() {
        let wrap = |e: CoreError| CoreError::Invalid(format!("{}行目: {}", i + 2, e));
        let row: Result<MonemyRow> = (|| {
            if r.len() != HEADER.len() { return bad("列数が一致しません。"); }
            let (date, kind, category, income, expense, title, memo) = (&r[0], &r[1], &r[2], &r[3], &r[4], &r[5], &r[6]);
            if date.len() != 10 || NaiveDate::parse_from_str(date, "%Y-%m-%d").is_err() { return bad("日付が不正です。"); }
            let (ty, ty_s) = match kind.as_str() { "収入" => (TransactionType::Income, "income"), "支出" => (TransactionType::Expense, "expense"), _ => return bad("収入・支出以外には対応していません。") };
            if !(if ty == TransactionType::Income { expense } else { income }).is_empty() { return bad("反対側の金額欄は空欄にしてください。"); }
            let amount = yen(if ty == TransactionType::Income { income } else { expense })?;
            let canon = canonical(date, ty_s, category, amount, title, memo);
            let e = occ.entry(canon.clone()).or_insert_with(|| (sha256(&canon), 0));
            e.1 += 1;
            let fingerprint = format!("{}:{}", e.0, e.1);
            let name = if category.is_empty() { "未分類" } else { category };
            let identity = format!("[{},{}]", serde_json::to_string(ty_s).unwrap_or_default(), serde_json::to_string(name).unwrap_or_default());
            let key = cats.entry(identity.clone()).or_insert_with(|| format!("custom_monemy_sha256_{}", sha256(&identity))).clone();
            Ok(MonemyRow { fingerprint, category_key: key, kind: ty, amount, date: date.clone(), category: category.clone(), title: title.clone(), memo: memo.clone() })
        })();
        out.push(row.map_err(wrap)?);
    }
    Ok(out)
}

#[derive(Debug, Clone)]
pub struct MonemyPlan {
    pub transactions: Vec<Transaction>,
    pub custom_categories: Vec<CategoryDef>,
    pub added: usize,
    pub duplicates: usize,
    pub income: f64,
    pub expense: f64,
    pub start_date: Option<String>,
    pub end_date: Option<String>,
}

/// 追加される取引を事前に計算する（プレビュー用）。確定は `apply_monemy_plan`。
pub fn plan_monemy_import(state: &FinanceState, rows: &[MonemyRow], account_id: &str) -> Result<MonemyPlan> {
    let Some(account) = state.accounts.iter().find(|a| a.id == account_id).filter(|a| a.currency.map_or(true, |c| c == CurrencyCode::Jpy) && a.kind != AccountType::Debit) else {
        return bad("取り込み先は円建ての口座を選んでください（デビットカードは対象外）。");
    };
    let imported: HashSet<&str> = state.transactions.iter().filter_map(|t| t.monemy_source.as_ref().filter(|s| s.account_id == account_id)).map(|s| s.fingerprint.as_str()).collect();
    let mut imported: HashSet<String> = imported.into_iter().map(String::from).collect();
    let mut cats: Vec<CategoryDef> = state.custom_categories.clone().unwrap_or_default();
    let mut plan = MonemyPlan { transactions: vec![], custom_categories: vec![], added: 0, duplicates: 0, income: 0.0, expense: 0.0, start_date: rows.first().map(|r| r.date.clone()), end_date: rows.first().map(|r| r.date.clone()) };
    for row in rows {
        if plan.start_date.as_ref().map_or(true, |s| row.date < *s) { plan.start_date = Some(row.date.clone()); }
        if plan.end_date.as_ref().map_or(true, |e| row.date > *e) { plan.end_date = Some(row.date.clone()); }
        if imported.contains(&row.fingerprint) { plan.duplicates += 1; continue; }
        imported.insert(row.fingerprint.clone());
        let name = if row.category.is_empty() { "未分類".to_string() } else { row.category.clone() };
        let kind = if row.kind == TransactionType::Income { CategoryKind::Income } else { CategoryKind::Expense };
        let prior = format!("custom_monemy_{}_{}", if kind == CategoryKind::Income { "income" } else { "expense" }, name);
        let category_id = if cats.iter().any(|c| c.id == prior) { prior } else { row.category_key.clone() };
        if !cats.iter().any(|c| c.id == category_id) {
            cats.push(CategoryDef { id: category_id.clone(), name: name.clone(), kind, color: "#64748B".into(), icon: None, memo: None, default_accounting_subject: None });
        }
        let mut tx = Transaction::new(row.kind, row.amount, &row.date, &category_id, account_id,
            if !row.title.is_empty() { &row.title } else if !row.category.is_empty() { &row.category } else { "Monemy取引" });
        tx.memo = Some(row.memo.clone());
        tx.ledger_id = account.ledger_id.clone();
        tx.scope = Some(if account.usage_scope == Some(UsageScope::Business) { TransactionScope::Business } else { TransactionScope::Personal });
        tx.monemy_source = Some(MonemySource { account_id: account_id.into(), fingerprint: row.fingerprint.clone() });
        if row.kind == TransactionType::Income { plan.income += row.amount } else { plan.expense += row.amount }
        plan.transactions.push(tx);
    }
    plan.added = plan.transactions.len();
    plan.custom_categories = cats;
    Ok(plan)
}

pub fn apply_monemy_plan(state: &mut FinanceState, plan: MonemyPlan) {
    if plan.added == 0 { return; }
    let batch = crate::ops::new_id("tx_monemy");
    let created: Vec<Transaction> = plan.transactions.into_iter().enumerate().map(|(i, mut t)| { t.id = format!("{batch}_{i}"); t }).collect();
    state.custom_categories = Some(plan.custom_categories);
    state.transactions.splice(0..0, created);
}
