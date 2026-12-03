use crate::types::*;
use std::collections::HashMap;

pub fn default_ledgers() -> Vec<Ledger> {
    let mk = |id: &str, name: &str, kind| Ledger { id: id.into(), name: name.into(), kind, icon: None, color: None, tax_exemptions: None };
    vec![mk("personal", "個人", UsageScope::Personal), mk("household", "家庭", UsageScope::Household), mk("business", "事業", UsageScope::Business)]
}

pub fn get_ledgers(state: &FinanceState) -> Vec<Ledger> {
    match &state.ledgers {
        Some(l) if !l.is_empty() => l.clone(),
        _ => default_ledgers(),
    }
}

pub fn ordered_ledgers(state: &FinanceState) -> Vec<Ledger> {
    let mut l = get_ledgers(state);
    if let Some(order) = state.ledger_order.as_ref().filter(|o| !o.is_empty()) {
        l.sort_by_key(|x| order.iter().position(|id| id == &x.id).unwrap_or(order.len()));
    }
    l
}

/// その年以前で最も新しい年の免税額。
pub fn ledger_tax_exemption(ledger: &Ledger, year: i32) -> (f64, Option<i32>) {
    let (mut amount, mut source) = (0.0, None::<i32>);
    for (key, value) in ledger.tax_exemptions.iter().flatten() {
        let Ok(y) = key.parse::<i32>() else { continue };
        if key.len() != 4 || y > year || source.is_some_and(|s| y <= s) || *value < 0.0 || value.fract() != 0.0 {
            continue;
        }
        source = Some(y);
        amount = *value;
    }
    (amount, source)
}

pub fn account_ledger<'a>(account: &Account, ledgers: &'a [Ledger]) -> &'a Ledger {
    let want = account.usage_scope.unwrap_or(UsageScope::Personal);
    ledgers.iter().find(|l| Some(&l.id) == account.ledger_id.as_ref()).or_else(|| ledgers.iter().find(|l| l.kind == want)).unwrap_or(&ledgers[0])
}

pub fn transaction_ledger<'a>(tx: &Transaction, accounts: &HashMap<&str, &Account>, ledgers: &'a [Ledger]) -> &'a Ledger {
    if let Some(l) = ledgers.iter().find(|l| Some(&l.id) == tx.ledger_id.as_ref()) {
        return l;
    }
    let ledger = accounts.get(tx.account_id.as_str()).map(|a| account_ledger(a, ledgers));
    if tx.scope == Some(TransactionScope::Business) && ledger.map(|l| l.kind) != Some(UsageScope::Business) {
        return ledgers.iter().find(|g| g.kind == UsageScope::Business).or(ledger).unwrap_or(&ledgers[0]);
    }
    ledger.or_else(|| ledgers.iter().find(|g| g.kind == UsageScope::Personal)).unwrap_or(&ledgers[0])
}

pub fn account_map(state: &FinanceState) -> HashMap<&str, &Account> {
    state.accounts.iter().map(|a| (a.id.as_str(), a)).collect()
}

/// 元帳で絞り込んだ状態（None は全体）。
pub fn filter_ledger(state: &FinanceState, id: Option<&str>) -> FinanceState {
    let Some(id) = id else { return state.clone() };
    let ledgers = get_ledgers(state);
    let accounts = account_map(state);
    let mut out = state.clone();
    out.accounts = state.accounts.iter().filter(|a| account_ledger(a, &ledgers).id == id).cloned().collect();
    out.transactions = state.transactions.iter().filter(|t| transaction_ledger(t, &accounts, &ledgers).id == id).cloned().collect();
    out
}

/// 元帳を削除し、口座・取引・予算などを移動先に付け替える。
pub fn remove_ledger(state: &FinanceState, id: &str, destination: &str) -> FinanceState {
    let ledgers = get_ledgers(state);
    let remaining: Vec<Ledger> = ledgers.iter().filter(|l| l.id != id).cloned().collect();
    if remaining.len() == ledgers.len() || !remaining.iter().any(|l| l.id == destination) {
        return state.clone();
    }
    let accounts = account_map(state);
    let mv = |lid: &str| if lid == id { destination.to_string() } else { lid.to_string() };
    let mut budgets: Vec<Budget> = state.budgets.iter().filter(|b| b.ledger_id.as_deref() != Some(id)).cloned().collect();
    for b in state.budgets.iter().filter(|b| b.ledger_id.as_deref() == Some(id)) {
        if let Some(dest) = budgets.iter_mut().find(|x| x.ledger_id.as_deref() == Some(destination) && x.category_id == b.category_id) {
            dest.monthly_limit += b.monthly_limit;
        } else {
            budgets.push(Budget { ledger_id: Some(destination.into()), ..b.clone() });
        }
    }
    let mut out = state.clone();
    out.ledgers = Some(remaining);
    out.budgets = budgets;
    for g in &mut out.savings_goals {
        if g.ledger_id.as_deref() == Some(id) { g.ledger_id = Some(destination.into()); }
    }
    for p in out.purchase_candidates.iter_mut().flatten() {
        if p.ledger_id.as_deref() == Some(id) { p.ledger_id = Some(destination.into()); }
    }
    out.accounts = state.accounts.iter().map(|a| Account { ledger_id: Some(mv(&account_ledger(a, &ledgers).id)), ..a.clone() }).collect();
    out.transactions = state.transactions.iter().map(|t| Transaction { ledger_id: Some(mv(&transaction_ledger(t, &accounts, &ledgers).id)), ..t.clone() }).collect();
    out
}
