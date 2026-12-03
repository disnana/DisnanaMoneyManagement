//! TS 版コアの出力（tools/gen-golden.ts で生成）と Rust 版を突き合わせる。
use dmm_core::credit_card::*;
use dmm_core::format::*;
use dmm_core::ledgers::*;
use dmm_core::metrics::*;
use dmm_core::ops::*;
use dmm_core::planning::*;
use dmm_core::purchase_plan::*;
use dmm_core::search::search_transactions;
use dmm_core::state::parse_state;
use dmm_core::tax::compute_tax_summary;
use dmm_core::*;
use serde_json::Value;

fn golden() -> Value {
    serde_json::from_str(include_str!("fixtures/golden.json")).unwrap()
}
fn f(v: &Value) -> f64 {
    v.as_f64().unwrap_or_else(|| panic!("not a number: {v}"))
}
fn close(a: f64, b: f64, what: &str) {
    assert!((a - b).abs() < 1e-6, "{what}: rust={a} ts={b}");
}
/// 整数と小数の違い（1 と 1.0）を無視して比べる。
fn norm(v: Value) -> Value {
    match v {
        Value::Number(n) => Value::from(n.as_f64().unwrap_or(0.0)),
        Value::Array(a) => Value::Array(a.into_iter().map(norm).collect()),
        Value::Object(o) => Value::Object(o.into_iter().map(|(k, v)| (k, norm(v))).collect()),
        other => other,
    }
}
fn state() -> FinanceState {
    parse_state(golden()["state"].clone()).expect("seed state must parse")
}

#[test]
fn state_roundtrips_without_losing_fields() {
    let g = golden();
    let s = state();
    let back = serde_json::to_value(&s).unwrap();
    // 再シリアライズした JSON が元の seed と同じ内容であること（キー順は問わない）
    assert_eq!(norm(back), norm(g["state"].clone()), "state JSON must round-trip exactly");
}

#[test]
fn balances() {
    let g = golden();
    let b = compute_account_balances(&state());
    for (id, v) in g["balances"].as_object().unwrap() {
        close(b[id], f(v), &format!("balance {id}"));
    }
}

#[test]
fn month_metrics() {
    let g = golden();
    let s = state();
    for (m, e) in g["months"].as_object().unwrap() {
        let mm = compute_month_metrics(&s, m);
        close(mm.cash.income, f(&e["income"]), "income");
        close(mm.cash.expense, f(&e["expense"]), "expense");
        close(mm.cash.net, f(&e["net"]), "net");
        for (key, rows) in [("categoryBreakdown", &mm.category_breakdown), ("incomeCategoryBreakdown", &mm.income_category_breakdown)] {
            let exp = e[key].as_array().unwrap();
            assert_eq!(rows.len(), exp.len(), "{m} {key} len");
            for (r, x) in rows.iter().zip(exp) {
                assert_eq!(r.category_id, x["categoryId"].as_str().unwrap());
                close(r.amount, f(&x["amount"]), "cat amount");
                close(r.share, f(&x["share"]), "cat share");
            }
        }
        let groups = group_by_date(&s.transactions.iter().filter(|t| t.date.starts_with(m.as_str())).cloned().collect::<Vec<_>>());
        let eg = e["groups"].as_array().unwrap();
        assert_eq!(groups.len(), eg.len());
        for (a, b) in groups.iter().zip(eg) {
            assert_eq!(a.date, b["date"].as_str().unwrap());
            assert_eq!(a.items.len(), b["n"].as_u64().unwrap() as usize);
            close(a.transfer, f(&b["transfer"]), "transfer");
        }
    }
}

#[test]
fn tax_summary() {
    let g = golden();
    let s = state();
    for (year, e) in g["taxYears"].as_object().unwrap() {
        let txs: Vec<Transaction> = s.transactions.iter().filter(|t| &t.date[..4] == year).cloned().collect();
        let t = compute_tax_summary(&txs, s.custom_categories.as_deref());
        close(t.total_income, f(&e["totalIncome"]), "totalIncome");
        close(t.total_withholding, f(&e["totalWithholding"]), "withholding");
        close(t.business_and_misc_income, f(&e["businessAndMiscIncome"]), "biz+misc");
        close(t.total_deductible_expense, f(&e["totalDeductibleExpense"]), "deductible");
        close(t.estimated_business_net, f(&e["estimatedBusinessNet"]), "net");
        let inc = e["incomeByTaxCategory"].as_array().unwrap();
        assert_eq!(t.income_by_tax_category.len(), inc.len());
        for (a, b) in t.income_by_tax_category.iter().zip(inc) {
            close(a.amount, f(&b["amount"]), "income line");
            assert_eq!(a.count, b["count"].as_u64().unwrap() as usize);
        }
        let sub = e["expenseBySubject"].as_array().unwrap();
        assert_eq!(t.expense_by_subject.len(), sub.len());
        for (a, b) in t.expense_by_subject.iter().zip(sub) {
            assert_eq!(a.subject, b["subject"].as_str().unwrap());
            close(a.gross, f(&b["gross"]), "gross");
            close(a.deductible, f(&b["deductible"]), "deductible line");
        }
    }
}

#[test]
fn credit_cards() {
    let g = golden();
    let s = state();
    let balances = compute_account_balances(&s);
    for (id, months) in g["cards"].as_object().unwrap() {
        let card = s.accounts.iter().find(|a| &a.id == id).unwrap();
        for (m, e) in months.as_object().unwrap() {
            let c = compute_credit_card_summary(card, &s.transactions, balances[id], m);
            for (name, got) in [
                ("thisMonthGross", c.this_month_gross), ("thisMonthSettled", c.this_month_settled), ("thisMonthRemaining", c.this_month_remaining),
                ("thisMonthUsage", c.this_month_usage), ("nextMonthGross", c.next_month_gross), ("nextMonthPrepaid", c.next_month_prepaid),
                ("nextMonthRemaining", c.next_month_remaining), ("totalUnpaidBalance", c.total_unpaid_balance), ("totalPrepaidCredit", c.total_prepaid_credit),
                ("creditLimit", c.credit_limit), ("availableCredit", c.available_credit), ("utilizationRatio", c.utilization_ratio),
            ] {
                close(got, f(&e[name]), &format!("{id} {m} {name}"));
            }
            assert_eq!(c.this_month_confirmed, e["thisMonthConfirmed"].as_bool().unwrap());
            assert_eq!(c.this_month_transactions.len(), e["thisN"].as_u64().unwrap() as usize);
            assert_eq!(c.next_month_transactions.len(), e["nextN"].as_u64().unwrap() as usize);
        }
    }
}

#[test]
fn misc() {
    let g = golden();
    let s = state();
    let m = &g["misc"];
    for (l, e) in get_ledgers(&s).iter().zip(m["ledgers"].as_array().unwrap()) {
        let fl = filter_ledger(&s, Some(&l.id));
        assert_eq!(fl.transactions.len(), e["txs"].as_u64().unwrap() as usize, "ledger {} txs", l.id);
        assert_eq!(fl.accounts.len(), e["accts"].as_u64().unwrap() as usize, "ledger {} accts", l.id);
    }
    let billing: Vec<String> = [("2026-12-15", 15.0, 1), ("2026-12-16", 15.0, 1), ("2026-01-31", 31.0, 2), ("2026-02-10", 10.0, 1)].iter().map(|(d, c, o)| billing_month_for_date(d, *c, *o)).collect();
    let eb: Vec<&str> = m["billing"].as_array().unwrap().iter().map(|v| v.as_str().unwrap()).collect();
    assert_eq!(billing, eb);
    assert_eq!(cycle_range_label("2026-12", 15.0, 1), m["cycle"].as_str().unwrap());
    let fmt = [format_jpy(1234567.0), format_jpy(-980.0), format_jpy(0.5), format_signed_jpy(1500.0, TransactionType::Income),
        format_signed_jpy(1500.0, TransactionType::Expense), short_date("2026-12-03"), format_foreign(1234.5, CurrencyCode::Usd)];
    let ef: Vec<&str> = m["fmt"].as_array().unwrap().iter().map(|v| v.as_str().unwrap()).collect();
    assert_eq!(fmt.to_vec(), ef);
    let p = installment_plan(100000.0, 12, 15.0).unwrap();
    let ep = &m["install"][0];
    close(p.monthly, f(&ep["monthly"]), "monthly");
    close(p.total, f(&ep["total"]), "total");
    close(p.interest, f(&ep["interest"]), "interest");
    let p0 = installment_plan(100000.0, 3, 0.0).unwrap();
    assert_eq!(p0.schedule, m["install"][1]["schedule"].as_array().unwrap().iter().map(f).collect::<Vec<_>>());
    assert!(installment_plan(0.0, 3, 0.0).is_none() && m["install"][2].is_null());
    let sp = plan_savings(&SavingsGoal { id: "g".into(), title: "t".into(), target_amount: 300000.0, current_amount: 120000.0, target_date: Some("2026-12-31".into()), monthly_contribution: Some(20000.0), ledger_id: None, note: None }, "2026-06-15");
    close(sp.remaining, f(&m["savings"]["remaining"]), "remaining");
    close(sp.monthly_required.unwrap(), f(&m["savings"]["monthlyRequired"]), "required");
    close(sp.monthly_shortfall.unwrap(), f(&m["savings"]["monthlyShortfall"]), "shortfall");
    close(sp.months_to_goal.unwrap(), f(&m["savings"]["monthsToGoal"]), "months");
    let af = m["afford"].as_array().unwrap();
    close(months_until_affordable(100.0, 50.0, 10.0).unwrap(), f(&af[0]), "afford0");
    close(months_until_affordable(100.0, 150.0, 0.0).unwrap(), f(&af[1]), "afford1");
    assert!(months_until_affordable(100.0, 50.0, 0.0).is_none() && af[2].is_null());
    close(average_monthly_net(&s, "2026-12", 3, None), f(&m["avgNet"]), "avgNet");
    let b = budget_overview(&s, "2026-12", None, &[]);
    close(b.limit, f(&m["budget"]["limit"]), "budget limit");
    close(b.spent, f(&m["budget"]["spent"]), "budget spent");
    assert_eq!(b.over_count as u64, m["budget"]["overCount"].as_u64().unwrap());
    let names = account_names(&s);
    let csv = build_transactions_csv(&s.transactions[..8], &names, s.custom_categories.as_deref());
    assert_eq!(csv, m["csv"].as_str().unwrap(), "CSV must be byte-identical");
    close(estimate_purchase_jpy(&ForeignPurchasePrice { currency: CurrencyCode::Usd, amount: 99.99, yen_per_unit: 152.3, fee_jpy: 300.0 }).unwrap(), f(&m["foreign"]), "foreign");
    let c = compare_purchase_cash(500000.0, 80000.0, 120000.0, 30000.0, 40000.0, true);
    close(c.bank_remaining, f(&m["cash"]["bankRemaining"]), "bankRemaining");
    close(c.free, f(&m["cash"]["free"]), "free");
    close(c.savings_used, f(&m["cash"]["savingsUsed"]), "savingsUsed");
    close(c.after_contribution_cut, f(&m["cash"]["afterContributionCut"]), "afterCut");
    for e in m["search"].as_array().unwrap() {
        let q = e["q"].as_str().unwrap();
        let n = search_transactions(&s.transactions, q, s.custom_categories.as_deref(), &names).len();
        assert_eq!(n as u64, e["n"].as_u64().unwrap(), "search {q}");
    }
    assert!(m["advances"].as_array().unwrap().is_empty());
}
