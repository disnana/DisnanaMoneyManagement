use crate::format::{days_in_month, effective_outflow, shift_month};
use crate::types::*;
use chrono::{Datelike, Duration, NaiveDate};
use std::collections::HashMap;

#[derive(Debug, Clone)]
pub struct CreditCardSummary {
    pub current_month_key: String,
    pub next_month_key: String,
    pub this_month_gross: f64,
    pub this_month_settled: f64,
    pub this_month_remaining: f64,
    pub this_month_confirmed: bool,
    pub this_month_usage: f64,
    pub next_month_gross: f64,
    pub next_month_prepaid: f64,
    pub next_month_remaining: f64,
    pub next_month_confirmed: bool,
    pub total_unpaid_balance: f64,
    pub total_prepaid_credit: f64,
    pub credit_limit: f64,
    pub available_credit: f64,
    pub utilization_ratio: f64,
    pub this_month_transactions: Vec<Transaction>,
    pub next_month_transactions: Vec<Transaction>,
    pub payment_day: f64,
    pub warning_days: f64,
}

fn normalize_closing_day(day: f64) -> i32 {
    if day.is_finite() { day.floor().clamp(1.0, 31.0) as i32 } else { 31 }
}

/// 利用日から請求月（引落月）を求める。
pub fn billing_month_for_date(date: &str, closing_day: f64, payment_month_offset: i32) -> String {
    let month = &date[..7.min(date.len())];
    let day: i32 = date.get(8..10).and_then(|d| d.parse().ok()).filter(|d: &i32| *d != 0).unwrap_or(1);
    let closing_month = if day <= normalize_closing_day(closing_day) { month.to_string() } else { shift_month(month, 1) };
    shift_month(&closing_month, payment_month_offset)
}

/// 「4/1 〜 4/30 利用分」のような期間表示。
pub fn cycle_range_label(billing_month: &str, closing_day: f64, payment_month_offset: i32) -> String {
    let closing_month = shift_month(billing_month, -payment_month_offset);
    let mut it = closing_month.split('-');
    let year: i32 = it.next().and_then(|v| v.parse().ok()).unwrap_or(1970);
    let month: u32 = it.next().and_then(|v| v.parse().ok()).unwrap_or(1);
    let day = normalize_closing_day(closing_day) as u32;
    let prev_month_days = if month == 1 { days_in_month(year - 1, 12) } else { days_in_month(year, month - 1) };
    let prev_close = day.min(prev_month_days);
    let (py, pm) = if month == 1 { (year - 1, 12) } else { (year, month - 1) };
    let start = NaiveDate::from_ymd_opt(py, pm, prev_close).map(|d| d + Duration::days(1)).unwrap_or_default();
    let end = day.min(days_in_month(year, month));
    format!("{}/{} 〜 {}/{} 利用分", start.month(), start.day(), month, end)
}

#[derive(Default)]
struct CardActivity {
    cycles: HashMap<String, (f64, Vec<Transaction>)>,
    usage: HashMap<String, f64>,
    payments: HashMap<String, f64>,
    unallocated: HashMap<String, f64>,
    prepaid_total: f64,
}

fn activity(card: &Account, txs: &[Transaction]) -> CardActivity {
    let closing = card.closing_day.unwrap_or(31.0);
    let offset = card.payment_month_offset.unwrap_or(1.0) as i32;
    let mut a = CardActivity::default();
    for tx in txs {
        let target = match tx.kind {
            TransactionType::Expense => Some(&tx.account_id),
            TransactionType::Transfer => tx.to_account_id.as_ref(),
            _ => None,
        };
        if target != Some(&card.id) {
            continue;
        }
        let month = tx.date.get(..7).unwrap_or("").to_string();
        if tx.kind == TransactionType::Expense {
            let charge = effective_outflow(tx);
            *a.usage.entry(month).or_default() += charge;
            let b = billing_month_for_date(&tx.date, closing, offset);
            let e = a.cycles.entry(b).or_default();
            e.0 += charge;
            e.1.push(tx.clone());
        } else {
            if tx.is_prepayment == Some(true) {
                a.prepaid_total += tx.amount;
            }
            match &tx.target_billing_month {
                Some(t) => *a.payments.entry(t.clone()).or_default() += tx.amount,
                None => *a.unallocated.entry(month).or_default() += tx.amount,
            }
        }
    }
    a
}

fn settled(a: &CardActivity, month: &str) -> f64 {
    a.payments.get(month).copied().unwrap_or(0.0) + a.unallocated.get(month).copied().unwrap_or(0.0)
}

fn confirmed_amount(v: Option<f64>) -> Option<f64> {
    v.filter(|a| *a >= 0.0 && a.fract() == 0.0)
}

fn sorted_purchases(c: Option<&(f64, Vec<Transaction>)>) -> Vec<Transaction> {
    let mut v = c.map(|c| c.1.clone()).unwrap_or_default();
    v.sort_by(|a, b| b.date.cmp(&a.date));
    v
}

pub fn compute_credit_card_summary(card: &Account, txs: &[Transaction], account_balance: f64, reference_month: &str) -> CreditCardSummary {
    let a = activity(card, txs);
    let next = shift_month(reference_month, 1);
    let cur_cycle = a.cycles.get(reference_month);
    let next_cycle = a.cycles.get(&next);
    let prepaid_next = a.payments.get(&next).copied().unwrap_or(0.0);
    let billings = card.confirmed_billings.as_ref();
    let cur_conf = confirmed_amount(billings.and_then(|b| b.get(reference_month).copied()));
    let next_conf = confirmed_amount(billings.and_then(|b| b.get(&next).copied()));
    let this_gross = cur_conf.unwrap_or_else(|| cur_cycle.map(|c| c.0).unwrap_or(0.0));
    let next_gross = next_conf.unwrap_or_else(|| next_cycle.map(|c| c.0).unwrap_or(0.0));
    let settled_this = settled(&a, reference_month);
    let unpaid = (-account_balance).max(0.0);
    let limit = card.credit_limit.unwrap_or(0.0);
    CreditCardSummary {
        current_month_key: reference_month.into(),
        next_month_key: next.clone(),
        this_month_gross: this_gross,
        this_month_settled: settled_this,
        this_month_remaining: (this_gross - settled_this).max(0.0),
        this_month_confirmed: cur_conf.is_some(),
        this_month_usage: a.usage.get(reference_month).copied().unwrap_or(0.0),
        next_month_gross: next_gross,
        next_month_prepaid: prepaid_next,
        next_month_remaining: (next_gross - prepaid_next).max(0.0),
        next_month_confirmed: next_conf.is_some(),
        total_unpaid_balance: unpaid,
        total_prepaid_credit: a.prepaid_total,
        credit_limit: limit,
        available_credit: if limit > 0.0 { (limit - unpaid).max(0.0) } else { 0.0 },
        utilization_ratio: if limit > 0.0 { unpaid / limit } else { 0.0 },
        this_month_transactions: sorted_purchases(cur_cycle),
        next_month_transactions: sorted_purchases(next_cycle),
        payment_day: card.payment_day.unwrap_or(27.0),
        warning_days: card.payment_warning_days.unwrap_or(0.0),
    }
}

/// 未払い明細の引落日が警告期間内なら、残り日数を返す。
pub fn payment_warning(s: &CreditCardSummary, today: &str, billing_month: Option<&str>) -> Option<i64> {
    if s.warning_days <= 0.0 {
        return None;
    }
    let today = NaiveDate::parse_from_str(today, "%Y-%m-%d").ok()?;
    for (month, amount) in [(&s.current_month_key, s.this_month_remaining), (&s.next_month_key, s.next_month_remaining)] {
        if amount <= 0.0 || billing_month.is_some_and(|b| b != month) {
            continue;
        }
        let mut it = month.split('-');
        let (y, m): (i32, u32) = (it.next()?.parse().ok()?, it.next()?.parse().ok()?);
        let day = (s.payment_day as u32).min(days_in_month(y, m)).max(1);
        let due = NaiveDate::from_ymd_opt(y, m, day)?;
        let days = (due - today).num_days();
        if days >= 0 && (days as f64) <= s.warning_days {
            return Some(days);
        }
    }
    None
}

/// 銀行口座に紐づくカードの引落予定（確定分と見込み分）。
pub fn bank_card_withdrawals(cards: &[Account], posted: &[Transaction], bank_id: &str, current_month: &str, through_month: &str) -> (f64, f64) {
    let (mut confirmed, mut estimated) = (0.0, 0.0);
    for card in cards {
        if card.kind != AccountType::Credit || card.linked_bank_account_id.as_deref() != Some(bank_id) {
            continue;
        }
        let valid_month = |m: &str| m.len() == 7 && m.as_bytes()[4] == b'-' && m[..4].chars().all(|c| c.is_ascii_digit()) && matches!(m[5..].parse::<u32>(), Ok(1..=12));
        let mut months: std::collections::BTreeSet<String> = card.confirmed_billings.iter().flatten().map(|(k, _)| k.clone()).filter(|m| valid_month(m) && m.as_str() <= through_month).collect();
        let a = activity(card, posted);
        for m in a.cycles.keys() {
            if m.as_str() >= current_month && m.as_str() <= through_month {
                months.insert(m.clone());
            }
        }
        for month in months {
            let actual = confirmed_amount(card.confirmed_billings.as_ref().and_then(|b| b.get(&month).copied()));
            let gross = actual.unwrap_or_else(|| a.cycles.get(&month).map(|c| c.0).unwrap_or(0.0));
            let remaining = (gross - settled(&a, &month)).max(0.0);
            if actual.is_some() { confirmed += remaining } else if month.as_str() >= current_month { estimated += remaining }
        }
    }
    (confirmed, estimated)
}
