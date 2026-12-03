//! 動作確認・スクリーンショット用のサンプルデータ。
use crate::format::{current_month_key, shift_month};
use crate::state::empty_state;
use crate::types::*;
use serde_json::Map;

fn acct(id: &str, name: &str, kind: AccountType, scope: UsageScope, balance: f64) -> Account {
    Account { id: id.into(), name: name.into(), kind, usage_scope: Some(scope), ledger_id: None, initial_balance: balance, currency: None, fx_rate_to_jpy: None,
        institution: None, note: None, closing_day: None, payment_day: None, payment_month_offset: None, payment_warning_days: None, confirmed_billings: None,
        credit_limit: None, linked_bank_account_id: None, extra: Map::new() }
}

pub fn sample_state(month: &str) -> FinanceState {
    let mut s = empty_state();
    let mut visa = acct("acc_visa", "Visa カード", AccountType::Credit, UsageScope::Business, 0.0);
    visa.closing_day = Some(15.0); visa.payment_day = Some(10.0); visa.payment_month_offset = Some(1.0); visa.credit_limit = Some(500_000.0);
    visa.linked_bank_account_id = Some("acc_bank".into()); visa.payment_warning_days = Some(5.0);
    s.accounts = vec![
        acct("acc_wallet", "財布（現金）", AccountType::Cash, UsageScope::Personal, 24_000.0),
        acct("acc_bank", "みずほ銀行", AccountType::Bank, UsageScope::Business, 1_850_000.0),
        visa,
        acct("acc_wise", "Wise", AccountType::ForeignBank, UsageScope::Business, 120_000.0),
    ];
    let m0 = month.to_string();
    let mut add = |date: String, kind, amount: f64, cat: &str, acc: &str, title: &str, biz: bool, f: &dyn Fn(&mut Transaction)| {
        let mut t = Transaction::new(kind, amount, &date, cat, acc, title);
        if biz { t.scope = Some(TransactionScope::Business); t.business_ratio = Some(100.0); }
        f(&mut t);
        t.id = format!("tx_sample_{}", s.transactions.len());
        s.transactions.push(t);
    };
    for back in 0..6 {
        let m = shift_month(&m0, -back);
        add(format!("{m}-25"), TransactionType::Income, 320_000.0, "side_income", "acc_bank", "株式会社サンプル 報酬", true,
            &|t| { t.income_tax_category = Some(IncomeTaxCategory::Business); t.withholding_tax = Some(32_670.0); t.counterparty = Some("株式会社サンプル".into()); });
        add(format!("{m}-27"), TransactionType::Expense, 120_000.0, "housing", "acc_bank", "家賃", true,
            &|t| { t.business_ratio = Some(60.0); t.accounting_subject = Some("地代家賃".into()); t.counterparty = Some("大家".into()); t.memo = Some("事務所兼自宅 床面積比".into()); });
        add(format!("{m}-12"), TransactionType::Expense, 18_420.0, "utilities", "acc_visa", "Amazon Web Services", true,
            &|t| { t.accounting_subject = Some("通信費".into()); t.counterparty = Some("AWS".into()); });
        add(format!("{m}-08"), TransactionType::Expense, 38_000.0, "food", "acc_wallet", "食費", false, &|_| {});
        add(format!("{m}-03"), TransactionType::Expense, 9_800.0, "transport", "acc_wallet", "交通費", false, &|_| {});
    }
    add(format!("{m0}-02"), TransactionType::Expense, 1_280.0, "dining", "acc_visa", "スターバックス 渋谷", true, &|t| { t.accounting_subject = Some("会議費".into()); });
    add(format!("{m0}-01"), TransactionType::Expense, 3_860.0, "daily", "acc_wallet", "イオン 日用品", false, &|_| {});
    add(format!("{m0}-01"), TransactionType::Income, 148_300.0, "side_income", "acc_wise", "Stripe 出金", true,
        &|t| { t.income_tax_category = Some(IncomeTaxCategory::Business); t.counterparty = Some("海外クライアント".into()); });
    s.transactions.sort_by(|a, b| b.date.cmp(&a.date));
    s.budgets = vec![
        Budget { category_id: "food".into(), monthly_limit: 50_000.0, ledger_id: None },
        Budget { category_id: "daily".into(), monthly_limit: 20_000.0, ledger_id: None },
        Budget { category_id: "transport".into(), monthly_limit: 30_000.0, ledger_id: None },
    ];
    s.recurring_items = vec![RecurringItem { id: "rec_rent".into(), title: "家賃".into(), kind: TransactionType::Expense, amount: 120_000.0, category_id: "housing".into(), account_id: "acc_bank".into(), day_of_month: 27.0, is_active: true, scope: Some(TransactionScope::Business), accounting_subject: Some("地代家賃".into()) }];
    s.savings_goals = vec![SavingsGoal { id: "goal_trip".into(), title: "旅行資金".into(), target_amount: 300_000.0, current_amount: 120_000.0, target_date: Some(format!("{}-12-31", &m0[..4])), monthly_contribution: Some(20_000.0), ledger_id: None, note: None }];
    s.purchase_candidates = Some(vec![PurchaseCandidate { id: "p1".into(), title: "ノートPC".into(), category_id: "education".into(), amount: 240_000.0, foreign_price: None, month: m0.clone(), ledger_id: None, priority: Some(1), note: None, url: None, installment: None, status: None, planned_date: None, account_id: None, purchased_at: None }]);
    s
}

pub fn sample_current() -> FinanceState {
    sample_state(&current_month_key())
}
