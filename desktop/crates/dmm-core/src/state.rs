//! 家計データの検証・バックアップ入出力。モバイル版（`financeState.ts` / `financeBackup.ts`）と同じ受け入れ条件。
use crate::error::{CoreError, Result};
use crate::planning::estimate_purchase_jpy;
use crate::types::*;
use serde_json::{Map, Value};
use std::collections::HashSet;

pub const BACKUP_FORMAT: &str = "dmm-finance-backup";

const ACCOUNT_TYPES: [&str; 8] = ["bank", "psp", "foreign_bank", "credit", "debit", "cash", "emoney", "investment"];
const USAGE: [&str; 3] = ["personal", "household", "business"];

const ACCOUNT_NUMBERS: [&str; 7] = ["initialBalance", "creditLimit", "closingDay", "paymentDay", "paymentMonthOffset", "paymentWarningDays", "fxRateToJpy"];
const TX_NUMBERS: [&str; 10] = ["amount", "pointUsed", "transferFee", "withholdingTax", "foreignGrossAmount", "fxRate", "platformTransferFee", "fxConversionFee", "netJpyAmount", "businessRatio"];

/// 旧バージョンは金額を文字列で保存していることがある。数値として読める文字列だけを数値にする。
fn coerce(obj: &mut Map<String, Value>, keys: &[&str]) -> Result<()> {
    for k in keys {
        let Some(v) = obj.get_mut(*k) else { continue };
        match v {
            Value::Null => { obj.remove(*k); }
            Value::Number(_) => {}
            Value::String(s) if !s.trim().is_empty() => {
                let n: f64 = s.trim().parse().map_err(|_| CoreError::Unreadable)?;
                *v = serde_json::Number::from_f64(n).map(Value::Number).ok_or(CoreError::Unreadable)?;
            }
            _ => return Err(CoreError::Unreadable),
        }
    }
    Ok(())
}

fn objects<'a>(root: &'a mut Map<String, Value>, key: &str) -> Result<Option<&'a mut Vec<Value>>> {
    match root.get_mut(key) {
        None | Some(Value::Null) => Ok(None),
        Some(Value::Array(a)) => Ok(Some(a)),
        Some(_) => Err(CoreError::Unreadable),
    }
}

fn unique(ids: impl Iterator<Item = String>) -> Result<()> {
    let mut seen = HashSet::new();
    for id in ids {
        if !seen.insert(id) {
            return Err(CoreError::Unreadable);
        }
    }
    Ok(())
}

/// JSON 値から検証済みの家計データを作る。
pub fn parse_state(mut value: Value) -> Result<FinanceState> {
    let root = value.as_object_mut().ok_or(CoreError::Unreadable)?;
    for required in ["accounts", "transactions"] {
        if !root.get(required).is_some_and(Value::is_array) {
            return Err(CoreError::Unreadable);
        }
    }
    for item in objects(root, "accounts")?.into_iter().flatten() {
        let o = item.as_object_mut().ok_or(CoreError::Unreadable)?;
        coerce(o, &ACCOUNT_NUMBERS)?;
        if !o.get("id").is_some_and(Value::is_string) || !o.get("name").is_some_and(Value::is_string) {
            return Err(CoreError::Unreadable);
        }
        if !o.get("type").and_then(Value::as_str).is_some_and(|t| ACCOUNT_TYPES.contains(&t)) {
            o.insert("type".into(), "bank".into());
        }
        match o.get("usageScope").and_then(Value::as_str) {
            Some(u) if USAGE.contains(&u) => {}
            _ => { o.insert("usageScope".into(), "personal".into()); }
        }
        if let Some(Value::Object(b)) = o.get_mut("confirmedBillings") {
            let keys: Vec<String> = b.keys().cloned().collect();
            coerce(b, &keys.iter().map(String::as_str).collect::<Vec<_>>())?;
        }
    }
    for item in objects(root, "transactions")?.into_iter().flatten() {
        let o = item.as_object_mut().ok_or(CoreError::Unreadable)?;
        coerce(o, &TX_NUMBERS)?;
        for k in ["id", "date", "title", "accountId"] {
            if !o.get(k).is_some_and(Value::is_string) {
                return Err(CoreError::Unreadable);
            }
        }
        if !matches!(o.get("type").and_then(Value::as_str), Some("income" | "expense" | "transfer")) {
            o.insert("type".into(), "expense".into());
        }
        o.entry("categoryId").or_insert_with(|| "other_expense".into());
    }
    for (key, nums) in [("budgets", &["monthlyLimit"][..]), ("recurringItems", &["amount", "dayOfMonth"][..]),
        ("savingsGoals", &["currentAmount", "targetAmount", "monthlyContribution"][..]),
        ("purchaseCandidates", &["amount"][..])] {
        for item in objects(root, key)?.into_iter().flatten() {
            coerce(item.as_object_mut().ok_or(CoreError::Unreadable)?, nums)?;
        }
    }
    let state: FinanceState = serde_json::from_value(value).map_err(|_| CoreError::Unreadable)?;
    unique(state.accounts.iter().map(|a| a.id.clone()))?;
    unique(state.transactions.iter().map(|t| t.id.clone()))?;
    unique(state.recurring_items.iter().map(|t| t.id.clone()))?;
    unique(state.savings_goals.iter().map(|t| t.id.clone()))?;
    unique(state.ledgers.iter().flatten().map(|t| t.id.clone()))?;
    unique(state.purchase_candidates.iter().flatten().map(|t| t.id.clone()))?;
    if state.purchase_candidates.iter().flatten().any(|p| p.foreign_price.as_ref().is_some_and(|f| estimate_purchase_jpy(f).is_none())) {
        return Err(CoreError::Unreadable);
    }
    Ok(state)
}

pub fn serialize_backup(state: &FinanceState, created_at: &str) -> Result<String> {
    let doc = serde_json::json!({ "format": BACKUP_FORMAT, "version": 1, "createdAt": created_at, "state": state });
    Ok(serde_json::to_string(&doc)?)
}

/// バージョン付きバックアップと、初期の Web 版が出力する素の JSON の両方を読む。
pub fn parse_backup(json: &str) -> Result<FinanceState> {
    let doc: Value = serde_json::from_str(json)?;
    if let Some(obj) = doc.as_object().filter(|o| o.contains_key("format")) {
        if obj.get("format").and_then(Value::as_str) != Some(BACKUP_FORMAT) || obj.get("version").and_then(Value::as_i64) != Some(1) {
            return Err(CoreError::Invalid("このバックアップ形式には対応していません。".into()));
        }
        return parse_state(obj.get("state").cloned().unwrap_or(Value::Null));
    }
    parse_state(doc)
}

pub fn empty_state() -> FinanceState {
    FinanceState {
        accounts: vec![Account {
            id: "acc_default_wallet".into(), name: "財布（現金）".into(), kind: AccountType::Cash, usage_scope: Some(UsageScope::Personal),
            ledger_id: None, initial_balance: 0.0, currency: None, fx_rate_to_jpy: None, institution: None, note: None, closing_day: None,
            payment_day: None, payment_month_offset: None, payment_warning_days: None, confirmed_billings: None, credit_limit: None,
            linked_bank_account_id: None, extra: Map::new(),
        }],
        ..Default::default()
    }
}
