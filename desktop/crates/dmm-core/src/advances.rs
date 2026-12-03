use crate::types::*;
use std::collections::BTreeMap;

/// 他人のために立て替えた支出。
pub fn is_advance(tx: &Transaction) -> bool {
    tx.kind == TransactionType::Expense && tx.advance.is_some()
}
/// 立替を回収した入金。
pub fn is_reimbursement(tx: &Transaction) -> bool {
    tx.kind == TransactionType::Income && tx.reimbursement_of.is_some()
}
/// 本当に自分の収支であるもの（立替と回収は素通し）。
pub fn is_own_flow(tx: &Transaction) -> bool {
    !is_advance(tx) && !is_reimbursement(tx)
}

pub fn pending_advances(txs: &[Transaction]) -> Vec<&Transaction> {
    let mut v: Vec<&Transaction> = txs.iter().filter(|t| is_advance(t) && t.advance.as_ref().is_some_and(|a| a.reimbursed_at.is_none())).collect();
    v.sort_by(|a, b| b.date.cmp(&a.date));
    v
}

/// 相手ごとの未回収額（多い順）。
pub fn pending_advance_totals(txs: &[Transaction]) -> Vec<(String, f64)> {
    let mut by: BTreeMap<String, f64> = BTreeMap::new();
    for t in pending_advances(txs) {
        let name = t.advance.as_ref().map(|a| a.for_whom.trim()).filter(|n| !n.is_empty()).unwrap_or("未設定");
        *by.entry(name.to_string()).or_default() += t.amount;
    }
    let mut v: Vec<_> = by.into_iter().collect();
    v.sort_by(|a, b| b.1.partial_cmp(&a.1).unwrap_or(std::cmp::Ordering::Equal));
    v
}

pub fn build_reimbursement_tx(advance: &Transaction, account_id: &str, date: &str) -> Transaction {
    let mut tx = Transaction::new(TransactionType::Income, advance.amount, date, "other_income", account_id, &format!("立替の回収: {}", advance.title));
    tx.memo = advance.advance.as_ref().filter(|a| !a.for_whom.is_empty()).map(|a| format!("{}から", a.for_whom));
    tx.scope = Some(TransactionScope::Personal);
    tx.ledger_id = advance.ledger_id.clone();
    tx.reimbursement_of = Some(advance.id.clone());
    tx
}
