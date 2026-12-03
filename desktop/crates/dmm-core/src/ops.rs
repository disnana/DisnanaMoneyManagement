//! 家計データの操作（モバイル版 `finance.ts` のストア操作に相当）。すべて `&mut FinanceState` を更新する純粋な関数。
use crate::advances::build_reimbursement_tx;
use crate::error::{invalid, Result};
use crate::format::{effective_outflow, transfer_total_fees};
use crate::ledgers::*;
use crate::purchase_plan::{build_purchase_transaction, mark_purchased};
use crate::types::*;
use std::collections::HashMap;
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};

static COUNTER: AtomicU64 = AtomicU64::new(0);

/// `tx_1700000000000_ab12` 形式の ID（既存データと同じ接頭辞）。
pub fn new_id(prefix: &str) -> String {
    let ms = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0);
    let n = COUNTER.fetch_add(1, Ordering::Relaxed);
    let nanos = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.subsec_nanos() as u64).unwrap_or(0);
    format!("{prefix}_{ms}_{:x}", (nanos ^ n.wrapping_mul(0x9E37_79B9)) & 0xFFFFF)
}

/// 口座ごとの残高。デビットカードの支払いは紐づく銀行口座から引く。
pub fn compute_account_balances(state: &FinanceState) -> HashMap<String, f64> {
    let mut map: HashMap<String, f64> = state.accounts.iter().map(|a| (a.id.clone(), a.initial_balance)).collect();
    let by_id: HashMap<&str, &Account> = state.accounts.iter().map(|a| (a.id.as_str(), a)).collect();
    for tx in &state.transactions {
        let acc = by_id.get(tx.account_id.as_str());
        let target = |map: &HashMap<String, f64>| -> String {
            match acc {
                Some(a) if a.kind == AccountType::Debit && a.linked_bank_account_id.as_ref().is_some_and(|l| map.contains_key(l)) => a.linked_bank_account_id.clone().unwrap(),
                _ => tx.account_id.clone(),
            }
        };
        match tx.kind {
            TransactionType::Income => {
                let t = target(&map);
                if let Some(b) = map.get_mut(&t) { *b += (tx.amount - tx.withholding_tax.unwrap_or(0.0)).max(0.0); }
            }
            TransactionType::Expense => {
                let t = target(&map);
                if let Some(b) = map.get_mut(&t) { *b -= effective_outflow(tx); }
            }
            TransactionType::Transfer => {
                if let Some(b) = map.get_mut(&tx.account_id) { *b -= effective_outflow(tx) + transfer_total_fees(tx); }
                if let Some(b) = tx.to_account_id.as_ref().and_then(|id| map.get_mut(id)) { *b += tx.amount; }
            }
        }
    }
    map
}

pub fn total_assets(balances: &HashMap<String, f64>) -> f64 {
    balances.values().sum()
}

pub fn account_names(state: &FinanceState) -> HashMap<String, String> {
    state.accounts.iter().map(|a| (a.id.clone(), a.name.clone())).collect()
}

// ---------- 取引 ----------

pub fn add_transaction(state: &mut FinanceState, mut tx: Transaction) -> String {
    tx.id = new_id("tx");
    let id = tx.id.clone();
    state.transactions.insert(0, tx);
    id
}

pub fn add_transactions_batch(state: &mut FinanceState, items: Vec<Transaction>) {
    let created: Vec<Transaction> = items.into_iter().enumerate().map(|(i, mut t)| { t.id = new_id(&format!("tx_{i}")); t }).collect();
    state.transactions.splice(0..0, created);
}

pub fn update_transaction(state: &mut FinanceState, id: &str, f: impl FnOnce(&mut Transaction)) -> Result<()> {
    match state.transactions.iter_mut().find(|t| t.id == id) {
        Some(t) => { f(t); Ok(()) }
        None => invalid("この取引はすでに削除されています。"),
    }
}

pub fn delete_transaction(state: &mut FinanceState, id: &str) -> bool {
    let before = state.transactions.len();
    state.transactions.retain(|t| t.id != id);
    state.transactions.len() != before
}

pub fn delete_settlement_group(state: &mut FinanceState, group: &str) {
    state.transactions.retain(|t| t.settlement_group_id.as_deref() != Some(group));
}

// ---------- 口座 ----------

pub fn add_account(state: &mut FinanceState, mut acc: Account) -> String {
    acc.id = new_id("acc");
    let id = acc.id.clone();
    state.accounts.push(acc);
    id
}

/// 口座の元帳を変えるとき、元帳が未指定の取引は元の元帳に固定する。
pub fn update_account(state: &mut FinanceState, id: &str, f: impl FnOnce(&mut Account)) {
    let ledgers = get_ledgers(state);
    let previous: Vec<Account> = state.accounts.clone();
    let prev_map: HashMap<&str, &Account> = previous.iter().map(|a| (a.id.as_str(), a)).collect();
    let before_ledger = state.accounts.iter().find(|a| a.id == id).and_then(|a| a.ledger_id.clone());
    if let Some(a) = state.accounts.iter_mut().find(|a| a.id == id) { f(a); }
    let after_ledger = state.accounts.iter().find(|a| a.id == id).and_then(|a| a.ledger_id.clone());
    if after_ledger.is_some() && after_ledger != before_ledger {
        for tx in state.transactions.iter_mut().filter(|t| t.account_id == id && t.ledger_id.is_none()) {
            tx.ledger_id = Some(transaction_ledger(tx, &prev_map, &ledgers).id.clone());
        }
    }
}

pub fn delete_account(state: &mut FinanceState, id: &str) {
    state.accounts.retain(|a| a.id != id);
}

pub fn reorder_accounts(state: &mut FinanceState, ids: &[String]) {
    state.accounts.sort_by_key(|a| ids.iter().position(|i| i == &a.id).unwrap_or(ids.len()));
}

pub fn set_confirmed_card_billing(state: &mut FinanceState, id: &str, month: &str, amount: Option<f64>) -> Result<()> {
    let ok_month = month.len() == 7 && month.as_bytes()[4] == b'-' && matches!(month[5..].parse::<u32>(), Ok(1..=12)) && month[..4].chars().all(|c| c.is_ascii_digit());
    if !ok_month || amount.is_some_and(|a| a < 0.0 || a.fract() != 0.0) {
        return invalid("請求月または金額が正しくありません。");
    }
    if let Some(a) = state.accounts.iter_mut().find(|a| a.id == id && a.kind == AccountType::Credit) {
        let b = a.confirmed_billings.get_or_insert_with(Default::default);
        match amount { Some(v) => { b.insert(month.into(), v); } None => { b.remove(month); } }
    }
    Ok(())
}

// ---------- カテゴリ・元帳 ----------

pub fn save_custom_category(state: &mut FinanceState, mut cat: CategoryDef, existing_id: Option<&str>) -> String {
    let id = existing_id.map(String::from).unwrap_or_else(|| new_id("custom"));
    cat.id = id.clone();
    let list = state.custom_categories.get_or_insert_with(Vec::new);
    match list.iter_mut().find(|c| c.id == id) { Some(slot) => *slot = cat, None => list.push(cat) }
    id
}

pub fn set_category_order(state: &mut FinanceState, kind: CategoryKind, ids: Vec<String>) {
    let mut seen = std::collections::HashSet::new();
    let ids: Vec<String> = ids.into_iter().filter(|i| seen.insert(i.clone())).collect();
    let order = state.category_order.get_or_insert_with(Default::default);
    if kind == CategoryKind::Income { order.income = Some(ids) } else { order.expense = Some(ids) }
}

pub fn set_category_hidden(state: &mut FinanceState, id: &str, hidden: bool) {
    let ids = state.hidden_category_ids.get_or_insert_with(Vec::new);
    ids.retain(|i| i != id);
    if hidden { ids.push(id.into()); }
}

pub fn set_ledger_order(state: &mut FinanceState, ids: Vec<String>) {
    let existing: Vec<String> = get_ledgers(state).into_iter().map(|l| l.id).collect();
    let mut seen = std::collections::HashSet::new();
    state.ledger_order = Some(ids.into_iter().filter(|i| existing.contains(i) && seen.insert(i.clone())).collect());
}

pub fn add_ledger(state: &mut FinanceState, name: &str, kind: UsageScope, icon: Option<String>, color: Option<String>) -> String {
    let id = new_id("ledger");
    let mut l = get_ledgers(state);
    l.push(Ledger { id: id.clone(), name: name.into(), kind, icon, color, tax_exemptions: None });
    state.ledgers = Some(l);
    id
}

pub fn update_ledger(state: &mut FinanceState, id: &str, name: Option<&str>, color: Option<String>) {
    let mut l = get_ledgers(state);
    for x in l.iter_mut().filter(|x| x.id == id) {
        if let Some(n) = name { x.name = n.into(); }
        if color.is_some() { x.color = color.clone(); }
    }
    state.ledgers = Some(l);
}

pub fn delete_ledger(state: &mut FinanceState, id: &str, destination: &str) {
    *state = remove_ledger(state, id, destination);
}

pub fn set_ledger_tax_exemption(state: &mut FinanceState, id: &str, year: i32, amount: Option<f64>) -> Result<()> {
    if !(1000..=9999).contains(&year) || amount.is_some_and(|a| a < 0.0 || a.fract() != 0.0) {
        return invalid("年または金額が正しくありません。");
    }
    let mut l = get_ledgers(state);
    for x in l.iter_mut().filter(|x| x.id == id) {
        let m = x.tax_exemptions.get_or_insert_with(Default::default);
        match amount { Some(v) => { m.insert(year.to_string(), v); } None => { m.remove(&year.to_string()); } }
    }
    state.ledgers = Some(l);
    Ok(())
}

// ---------- 予算・定期・貯蓄・購入計画 ----------

pub fn upsert_budget(state: &mut FinanceState, budget: Budget) {
    match state.budgets.iter_mut().find(|b| b.category_id == budget.category_id && b.ledger_id == budget.ledger_id) {
        Some(b) => *b = budget,
        None => state.budgets.push(budget),
    }
}

pub fn remove_budget(state: &mut FinanceState, category_id: &str, ledger_id: Option<&str>) {
    state.budgets.retain(|b| b.category_id != category_id || b.ledger_id.as_deref() != ledger_id);
}

pub fn add_recurring_item(state: &mut FinanceState, mut item: RecurringItem) {
    item.id = new_id("rec");
    state.recurring_items.push(item);
}

pub fn delete_recurring_item(state: &mut FinanceState, id: &str) {
    state.recurring_items.retain(|r| r.id != id);
}

/// 定期項目をその月の取引として記録する（同じ月に二重記録しない）。
pub fn record_recurring_for_month(state: &mut FinanceState, item_id: &str, month: &str) -> Result<String> {
    let item = state.recurring_items.iter().find(|r| r.id == item_id).cloned();
    let Some(item) = item else { return invalid("定期項目が見つかりません。") };
    let prefix = format!("{month}-");
    if state.transactions.iter().any(|t| t.recurring_id.as_deref() == Some(item_id) && t.date.starts_with(&prefix)) {
        return invalid("この月の定期項目はすでに記録されています。");
    }
    let day = item.day_of_month.clamp(1.0, 28.0) as u32;
    let mut tx = Transaction::new(item.kind, item.amount, &format!("{month}-{day:02}"), &item.category_id, &item.account_id, &item.title);
    tx.recurring_id = Some(item.id.clone());
    tx.scope = Some(item.scope.unwrap_or(TransactionScope::Personal));
    tx.accounting_subject = item.accounting_subject.clone();
    tx.business_ratio = Some(if item.scope == Some(TransactionScope::Business) { 100.0 } else { 0.0 });
    tx.id = new_id("tx_rec");
    let id = tx.id.clone();
    state.transactions.insert(0, tx);
    Ok(id)
}

pub fn add_savings_goal(state: &mut FinanceState, mut g: SavingsGoal) {
    g.id = new_id("goal");
    state.savings_goals.push(g);
}

pub fn delete_savings_goal(state: &mut FinanceState, id: &str) {
    state.savings_goals.retain(|g| g.id != id);
}

pub fn contribute_to_goal(state: &mut FinanceState, id: &str, delta: f64) {
    if let Some(g) = state.savings_goals.iter_mut().find(|g| g.id == id) {
        g.current_amount = (g.current_amount + delta).max(0.0);
    }
}

pub fn save_purchase_candidate(state: &mut FinanceState, mut item: PurchaseCandidate, existing_id: Option<&str>) {
    let list = state.purchase_candidates.get_or_insert_with(Vec::new);
    match existing_id {
        Some(id) => { item.id = id.into(); if let Some(s) = list.iter_mut().find(|c| c.id == id) { *s = item; } }
        None => { item.id = new_id("purchase"); list.push(item); }
    }
}

pub fn remove_purchase_candidate(state: &mut FinanceState, id: &str) {
    if let Some(l) = state.purchase_candidates.as_mut() { l.retain(|c| c.id != id); }
}

/// 立替を回収済みにして、回収の入金を記録する。
pub fn reimburse_advance(state: &mut FinanceState, id: &str, account_id: &str, date: &str) -> Result<()> {
    let Some(adv) = state.transactions.iter().find(|t| t.id == id).cloned() else { return invalid("この立替は回収できる状態ではありません。") };
    if adv.kind != TransactionType::Expense || adv.advance.as_ref().map_or(true, |a| a.reimbursed_at.is_some()) {
        return invalid("この立替は回収できる状態ではありません。");
    }
    if !state.accounts.iter().any(|a| a.id == account_id) {
        return invalid("回収先の口座を確認してください。");
    }
    let ledgers = get_ledgers(state);
    let accounts = account_map(state);
    let ledger_id = transaction_ledger(&adv, &accounts, &ledgers).id.clone();
    drop(accounts);
    let mut base = adv.clone();
    base.ledger_id = Some(ledger_id);
    let mut income = build_reimbursement_tx(&base, account_id, date);
    income.id = new_id("tx");
    let income_id = income.id.clone();
    for t in state.transactions.iter_mut().filter(|t| t.id == id) {
        if let Some(a) = t.advance.as_mut() { a.reimbursed_at = Some(date.into()); a.reimbursement_tx_id = Some(income_id.clone()); }
    }
    state.transactions.insert(0, income);
    Ok(())
}

/// 購入候補を購入済みにして、支出を記録する。
pub fn record_purchase(state: &mut FinanceState, id: &str, account_id: &str, date: &str) -> Result<()> {
    let Some(c) = state.purchase_candidates.iter().flatten().find(|c| c.id == id).cloned() else { return invalid("この購入はすでに処理されています。") };
    if c.status == Some(PurchaseStatus::Purchased) {
        return invalid("この購入はすでに処理されています。");
    }
    if !state.accounts.iter().any(|a| a.id == account_id) {
        return invalid("支払い口座を確認してください。");
    }
    let mut tx = build_purchase_transaction(&c, account_id, date);
    tx.id = new_id("tx");
    state.transactions.insert(0, tx);
    if let Some(list) = state.purchase_candidates.as_mut() {
        for item in list.iter_mut().filter(|i| i.id == id) { *item = mark_purchased(item, date); }
    }
    Ok(())
}
