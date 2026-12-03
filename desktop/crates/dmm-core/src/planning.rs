use crate::format::{js_round, shift_month};
use crate::ledgers::filter_ledger;
use crate::metrics::compute_month_metrics;
use crate::types::*;
use chrono::NaiveDate;

pub const FOREIGN_PURCHASE_CURRENCIES: [CurrencyCode; 4] = [CurrencyCode::Usd, CurrencyCode::Eur, CurrencyCode::Gbp, CurrencyCode::Aud];

pub fn estimate_purchase_jpy(p: &ForeignPurchasePrice) -> Option<f64> {
    if !FOREIGN_PURCHASE_CURRENCIES.contains(&p.currency) || !(p.amount.is_finite() && p.amount > 0.0)
        || !(p.yen_per_unit.is_finite() && p.yen_per_unit > 0.0) || p.fee_jpy < 0.0 || p.fee_jpy.fract() != 0.0 {
        return None;
    }
    let total = js_round(p.amount * p.yen_per_unit) + p.fee_jpy;
    (total > 0.0).then_some(total)
}

#[derive(Debug, Clone, PartialEq)]
pub struct PurchaseAssessment {
    pub available: f64,
    pub remaining: f64,
    pub shortfall: f64,
}

pub fn assess_purchase(limit: Option<f64>, spent: f64, amount: f64) -> Option<PurchaseAssessment> {
    let limit = limit?;
    let remaining = limit - spent - amount;
    Some(PurchaseAssessment { available: (limit - spent).max(0.0), remaining, shortfall: (-remaining).max(0.0) })
}

pub fn assess_purchase_for_month(state: &FinanceState, month: &str, category_id: &str, amount: f64, ledger_id: Option<&str>) -> Option<PurchaseAssessment> {
    let budget = state.budgets.iter().find(|b| b.ledger_id.as_deref() == ledger_id && b.category_id == category_id)?;
    let m = compute_month_metrics(&filter_ledger(state, ledger_id), month);
    let spent = m.category_breakdown.iter().find(|c| c.category_id == category_id).map(|c| c.amount).unwrap_or(0.0);
    assess_purchase(Some(budget.monthly_limit), spent, amount)
}

#[derive(Debug, Clone, PartialEq)]
pub struct CashComparison {
    pub bank_remaining: f64,
    pub free: f64,
    pub savings_used: f64,
    pub after_savings: f64,
    pub contribution_cut: f64,
    pub after_contribution_cut: f64,
}

pub fn compare_purchase_cash(balance: f64, card_withdrawals: f64, price: f64, contribution: f64, savings_available: f64, same_account: bool) -> CashComparison {
    let bank_remaining = balance - card_withdrawals - price;
    let reserved = if same_account { savings_available } else { 0.0 };
    let free = bank_remaining - contribution - reserved;
    let gap = (-free).max(0.0);
    let savings_used = gap.min(savings_available);
    let contribution_cut = gap.min(contribution);
    CashComparison { bank_remaining, free, savings_used, after_savings: free + savings_used, contribution_cut, after_contribution_cut: free + contribution_cut }
}

pub fn is_planning_date(date: &str) -> bool {
    date.len() == 10 && NaiveDate::parse_from_str(date, "%Y-%m-%d").is_ok()
}

#[derive(Debug, Clone, PartialEq)]
pub struct SavingsPlan {
    pub remaining: f64,
    pub overdue: bool,
    pub monthly_required: Option<f64>,
    pub monthly_shortfall: Option<f64>,
    pub months_to_goal: Option<f64>,
}

pub fn plan_savings(goal: &SavingsGoal, today: &str) -> SavingsPlan {
    let remaining = (goal.target_amount - goal.current_amount).max(0.0);
    let contribution = goal.monthly_contribution.unwrap_or(0.0);
    let target = goal.target_date.as_deref().filter(|d| is_planning_date(d));
    let ym = |s: &str| -> (i32, i32) {
        let mut it = s.split('-');
        (it.next().and_then(|v| v.parse().ok()).unwrap_or(0), it.next().and_then(|v| v.parse().ok()).unwrap_or(0))
    };
    let (ny, nm) = ym(today);
    let (ty, tm) = ym(target.unwrap_or(today));
    let months = ((ty - ny) * 12 + tm - nm + 1) as f64;
    let overdue = remaining > 0.0 && target.is_some_and(|t| t < today);
    let monthly_required = target.filter(|t| *t >= today).map(|_| (remaining / months).ceil());
    SavingsPlan {
        remaining,
        overdue,
        monthly_required,
        monthly_shortfall: monthly_required.map(|r| (r - contribution).max(0.0)),
        months_to_goal: if remaining == 0.0 { Some(0.0) } else if contribution > 0.0 { Some((remaining / contribution).ceil()) } else { None },
    }
}

/// 直近 `months` か月（当月を除く）の平均収支。
pub fn average_monthly_net(state: &FinanceState, month: &str, months: i32, ledger_id: Option<&str>) -> f64 {
    let scoped = filter_ledger(state, ledger_id);
    let sum: f64 = (1..=months).map(|i| compute_month_metrics(&scoped, &shift_month(month, -i)).cash.net).sum();
    js_round(sum / months as f64)
}
