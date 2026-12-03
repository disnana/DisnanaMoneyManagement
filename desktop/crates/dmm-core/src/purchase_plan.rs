use crate::categories::get_category;
use crate::ledgers::filter_ledger;
use crate::metrics::compute_month_metrics;
use crate::types::*;

#[derive(Debug, Clone, PartialEq)]
pub struct InstallmentPlan {
    pub monthly: f64,
    pub total: f64,
    pub interest: f64,
    pub schedule: Vec<f64>,
}

/// 元利均等払い。年率 0% は等分。
pub fn installment_plan(amount: f64, count: i32, annual_rate_pct: f64) -> Option<InstallmentPlan> {
    if !(amount.is_finite() && amount > 0.0) || !(1..=120).contains(&count) || !(0.0..=100.0).contains(&annual_rate_pct) {
        return None;
    }
    let r = annual_rate_pct / 100.0 / 12.0;
    let n = count as f64;
    let monthly = if r == 0.0 { (amount / n).ceil() } else { ((amount * r) / (1.0 - (1.0 + r).powf(-n))).ceil() };
    let total = if r == 0.0 { amount } else { monthly * n };
    let mut schedule = vec![monthly; count as usize];
    if r == 0.0 {
        schedule[count as usize - 1] = amount - monthly * (n - 1.0);
    }
    Some(InstallmentPlan { monthly: schedule[0], total, interest: (total - amount).max(0.0), schedule })
}

/// 買えるようになるまでの月数。0 は今すぐ、None は今のペースでは不可能。
pub fn months_until_affordable(price: f64, available: f64, monthly_surplus: f64) -> Option<f64> {
    if price <= available { return Some(0.0); }
    if monthly_surplus <= 0.0 { return None; }
    Some(((price - available) / monthly_surplus).ceil())
}

#[derive(Debug, Clone)]
pub struct BudgetItem {
    pub category_id: String,
    pub name: String,
    pub color: String,
    pub limit: f64,
    pub spent: f64,
    pub over: bool,
}

#[derive(Debug, Clone, Default)]
pub struct BudgetOverview {
    pub limit: f64,
    pub spent: f64,
    pub ratio: f64,
    pub items: Vec<BudgetItem>,
    pub over_count: usize,
}

pub fn budget_overview(state: &FinanceState, month: &str, ledger_id: Option<&str>, extras: &[(String, f64)]) -> BudgetOverview {
    let m = compute_month_metrics(&filter_ledger(state, ledger_id), month);
    let custom = state.custom_categories.as_deref();
    let mut items: Vec<BudgetItem> = state.budgets.iter().filter(|b| b.ledger_id.as_deref() == ledger_id).map(|b| {
        let c = get_category(&b.category_id, custom);
        let base = m.category_breakdown.iter().find(|x| x.category_id == b.category_id).map(|x| x.amount).unwrap_or(0.0);
        let extra: f64 = extras.iter().filter(|e| e.0 == b.category_id).map(|e| e.1).sum();
        let spent = base + extra;
        BudgetItem { category_id: b.category_id.clone(), name: c.name, color: c.color, limit: b.monthly_limit, spent, over: spent > b.monthly_limit }
    }).collect();
    let ratio = |i: &BudgetItem| i.spent / if i.limit == 0.0 { 1.0 } else { i.limit };
    items.sort_by(|a, b| ratio(b).partial_cmp(&ratio(a)).unwrap_or(std::cmp::Ordering::Equal));
    let limit: f64 = items.iter().map(|i| i.limit).sum();
    let spent: f64 = items.iter().map(|i| i.spent).sum();
    let over_count = items.iter().filter(|i| i.over).count();
    BudgetOverview { limit, spent, ratio: if limit > 0.0 { spent / limit } else { 0.0 }, items, over_count }
}

pub fn priority_label(p: u8) -> &'static str {
    match p { 1 => "今すぐ", 3 => "いつか", _ => "そのうち" }
}

pub fn status_of(c: &PurchaseCandidate) -> PurchaseStatus {
    c.status.unwrap_or(PurchaseStatus::Candidate)
}

pub fn sort_candidates(items: &mut [PurchaseCandidate]) {
    items.sort_by(|a, b| a.priority.unwrap_or(2).cmp(&b.priority.unwrap_or(2)).then(a.amount.partial_cmp(&b.amount).unwrap_or(std::cmp::Ordering::Equal)));
}

#[derive(Debug, Default)]
pub struct PurchaseGroups {
    pub candidates: Vec<PurchaseCandidate>,
    pub confirmed: Vec<PurchaseCandidate>,
    pub purchased: Vec<PurchaseCandidate>,
}

pub fn group_purchases(items: &[PurchaseCandidate]) -> PurchaseGroups {
    let by = |s| items.iter().filter(|i| status_of(i) == s).cloned().collect::<Vec<_>>();
    let mut g = PurchaseGroups { candidates: by(PurchaseStatus::Candidate), confirmed: by(PurchaseStatus::Confirmed), purchased: by(PurchaseStatus::Purchased) };
    sort_candidates(&mut g.candidates);
    g.confirmed.sort_by(|a, b| a.planned_date.as_deref().unwrap_or("9999").cmp(b.planned_date.as_deref().unwrap_or("9999")));
    g.purchased.sort_by(|a, b| b.purchased_at.as_deref().unwrap_or("").cmp(a.purchased_at.as_deref().unwrap_or("")));
    g
}

/// 購入済みにしたときに記録する支出。
pub fn build_purchase_transaction(c: &PurchaseCandidate, account_id: &str, date: &str) -> Transaction {
    let mut tx = Transaction::new(TransactionType::Expense, c.amount, date, &c.category_id, account_id, &c.title);
    tx.memo = c.note.clone().filter(|n| !n.is_empty());
    tx.ledger_id = c.ledger_id.clone();
    tx
}

pub fn confirm_purchase(c: &PurchaseCandidate, amount: f64, planned_date: &str, account_id: &str, installment: Option<Installment>) -> PurchaseCandidate {
    PurchaseCandidate { status: Some(PurchaseStatus::Confirmed), amount, planned_date: Some(planned_date.into()), account_id: Some(account_id.into()), installment, purchased_at: None, ..c.clone() }
}

pub fn revert_to_candidate(c: &PurchaseCandidate) -> PurchaseCandidate {
    PurchaseCandidate { status: Some(PurchaseStatus::Candidate), planned_date: None, account_id: None, purchased_at: None, ..c.clone() }
}

pub fn mark_purchased(c: &PurchaseCandidate, date: &str) -> PurchaseCandidate {
    PurchaseCandidate { status: Some(PurchaseStatus::Purchased), purchased_at: Some(date.into()), ..c.clone() }
}
