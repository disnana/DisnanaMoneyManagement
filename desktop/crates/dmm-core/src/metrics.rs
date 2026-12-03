use crate::advances::is_own_flow;
use crate::categories::get_category;
use crate::format::transfer_total_fees;
use crate::types::*;
use std::collections::BTreeMap;

#[derive(Debug, Clone, PartialEq)]
pub struct CategoryShare {
    pub category_id: String,
    pub name: String,
    pub color: String,
    pub amount: f64,
    pub share: f64,
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct CashFlow {
    pub income: f64,
    pub expense: f64,
    pub net: f64,
}

#[derive(Debug, Clone, Default)]
pub struct MonthMetrics {
    pub cash: CashFlow,
    pub category_breakdown: Vec<CategoryShare>,
    pub income_category_breakdown: Vec<CategoryShare>,
}

fn add_cash_flow(totals: &mut CashFlow, tx: &Transaction, cats: Option<(&mut BTreeMap<String, f64>, &mut BTreeMap<String, f64>)>) {
    if !is_own_flow(tx) {
        return;
    }
    let transfer = tx.kind == TransactionType::Transfer;
    let amount = if transfer { transfer_total_fees(tx) } else { tx.amount };
    if transfer && amount <= 0.0 {
        return;
    }
    let income_side = tx.kind == TransactionType::Income;
    if income_side { totals.income += amount } else { totals.expense += amount }
    totals.net = totals.income - totals.expense;
    if let Some((inc, exp)) = cats {
        let key = if transfer { "transfer_fee".to_string() } else { tx.category_id.clone() };
        *(if income_side { inc } else { exp }).entry(key).or_default() += amount;
    }
}

pub fn month_transactions<'a>(txs: &'a [Transaction], month: &str) -> impl Iterator<Item = &'a Transaction> {
    let prefix = format!("{month}-");
    txs.iter().filter(move |t| t.date.starts_with(&prefix))
}

pub fn compute_cash_flow<'a>(txs: impl IntoIterator<Item = &'a Transaction>) -> CashFlow {
    let mut t = CashFlow::default();
    for tx in txs {
        add_cash_flow(&mut t, tx, None);
    }
    t
}

pub fn compute_month_cash_flow(txs: &[Transaction], month: &str) -> CashFlow {
    compute_cash_flow(month_transactions(txs, month))
}

fn breakdown(amounts: BTreeMap<String, f64>, total: f64, custom: Option<&[CategoryDef]>) -> Vec<CategoryShare> {
    let mut v: Vec<CategoryShare> = amounts
        .into_iter()
        .map(|(id, amount)| {
            let (name, color) = if id == "transfer_fee" {
                ("振替・振込手数料".to_string(), "#64748B".to_string())
            } else {
                let c = get_category(&id, custom);
                (c.name, c.color)
            };
            CategoryShare { category_id: id, name, color, amount, share: if total > 0.0 { amount / total } else { 0.0 } }
        })
        .collect();
    v.sort_by(|a, b| b.amount.partial_cmp(&a.amount).unwrap_or(std::cmp::Ordering::Equal));
    v
}

/// 月の収入・支出（振替手数料は支出）とカテゴリ別内訳。
pub fn compute_month_metrics(state: &FinanceState, month: &str) -> MonthMetrics {
    let mut cash = CashFlow::default();
    let (mut inc, mut exp) = (BTreeMap::new(), BTreeMap::new());
    for tx in month_transactions(&state.transactions, month) {
        add_cash_flow(&mut cash, tx, Some((&mut inc, &mut exp)));
    }
    let custom = state.custom_categories.as_deref();
    MonthMetrics {
        category_breakdown: breakdown(exp, cash.expense, custom),
        income_category_breakdown: breakdown(inc, cash.income, custom),
        cash,
    }
}

#[derive(Debug, Clone)]
pub struct DayGroup {
    pub date: String,
    pub items: Vec<Transaction>,
    pub cash: CashFlow,
    pub transfer: f64,
}

/// 新しい日付から順。立替などの素通しも一覧には残す。
pub fn group_by_date(txs: &[Transaction]) -> Vec<DayGroup> {
    let mut map: BTreeMap<String, DayGroup> = BTreeMap::new();
    for tx in txs {
        let g = map.entry(tx.date.clone()).or_insert_with(|| DayGroup { date: tx.date.clone(), items: vec![], cash: CashFlow::default(), transfer: 0.0 });
        g.items.push(tx.clone());
        add_cash_flow(&mut g.cash, tx, None);
        if tx.kind == TransactionType::Transfer {
            g.transfer += tx.amount;
        }
    }
    let mut v: Vec<DayGroup> = map.into_values().collect();
    v.reverse();
    v
}
