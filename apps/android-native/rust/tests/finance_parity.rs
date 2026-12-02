use mane_finance::{CashFlow, DailyCashFlow, FinanceIndex, FinanceRow, Kind};

fn row(date: &str, kind: Kind, amount: i64) -> FinanceRow<'_> {
    FinanceRow {
        date,
        kind,
        amount,
        transfer_fee: 0,
        platform_transfer_fee: 0,
        fx_conversion_fee: 0,
        advance: false,
        reimbursement: false,
        title: "",
        memo: "",
        counterparty: "",
        accounting_subject: "",
        category: "",
        account: "",
        destination: "",
    }
}

#[test]
fn cash_flow_counts_own_income_expenses_and_only_positive_transfer_fees() {
    let january_income = row("2026-01-05", Kind::Income, 100_000);
    let january_expense = row("2026-01-27", Kind::Expense, 850);
    let mut advance = row("2026-01-23", Kind::Expense, 2_400);
    advance.advance = true;
    let mut repayment = row("2026-01-24", Kind::Income, 2_400);
    repayment.reimbursement = true;
    let mut transfer = row("2026-01-31", Kind::Transfer, 30_000);
    transfer.transfer_fee = 110;
    transfer.platform_transfer_fee = 20;
    transfer.fx_conversion_fee = 5;
    let mut negative_fee = row("2026-01-28", Kind::Transfer, 5_000);
    negative_fee.transfer_fee = -10;
    let february = row("2026-02-01", Kind::Expense, 500);
    let core = FinanceIndex::build(
        [
            january_income,
            january_expense,
            advance,
            repayment,
            transfer,
            negative_fee,
            february,
        ]
        .into_iter(),
    )
    .unwrap();

    assert_eq!(
        core.cash_flow(Some("2026-01-01"), Some("2026-01-31")),
        Ok(CashFlow {
            income: 100_000,
            expense: 985,
            net: 99_015
        })
    );
    assert_eq!(
        core.cash_flow(Some("2026-01-31"), Some("2026-01-31")),
        Ok(CashFlow {
            income: 0,
            expense: 135,
            net: -135
        })
    );
    assert_eq!(
        core.cash_flow(None, None),
        Ok(CashFlow {
            income: 100_000,
            expense: 1_485,
            net: 98_515
        })
    );
    assert_eq!(
        core.cash_flow(Some("2027-01-01"), None),
        Ok(CashFlow::default())
    );
    assert_eq!(
        core.cash_flow(Some("2026-02-01"), Some("2026-01-01")),
        Ok(CashFlow::default())
    );
}

#[test]
fn aggregate_keeps_i64_exact_and_reports_overflow_without_invalidating_the_index() {
    let rows = [
        row("2026-01-01", Kind::Income, i64::MAX),
        row("2026-01-02", Kind::Income, 1),
        row("2026-01-03", Kind::Expense, 9_007_199_254_740_993),
    ];
    let core = FinanceIndex::build(rows.into_iter()).unwrap();

    assert!(core.cash_flow(None, None).is_err());
    let expense = core.cash_flow(Some("2026-01-03"), None).unwrap();
    assert_eq!(expense.expense, 9_007_199_254_740_993);
    assert_eq!(expense.net, -9_007_199_254_740_993);
    assert!(FinanceIndex::build([row("2026-02-29", Kind::Expense, 1)].into_iter()).is_err());
    assert!(FinanceIndex::build([row("2028-02-29", Kind::Expense, 1)].into_iter()).is_ok());
}

#[test]
fn daily_cash_flow_matches_one_day_totals_and_keeps_calendar_counts() {
    let mut transfer = row("2028-02-29", Kind::Transfer, 30_000);
    transfer.transfer_fee = 110;
    transfer.platform_transfer_fee = 20;
    transfer.fx_conversion_fee = -5;
    let mut refund_transfer = row("2028-02-29", Kind::Transfer, -100);
    refund_transfer.transfer_fee = -10;
    let mut advance = row("2028-02-27", Kind::Expense, 2_400);
    advance.advance = true;
    let mut reimbursement = row("2028-02-27", Kind::Income, 2_400);
    reimbursement.reimbursement = true;
    let core = FinanceIndex::build(
        [
            transfer,
            row("2028-03-01", Kind::Income, 600),
            advance,
            row("2028-01-31", Kind::Income, 1_000),
            row("2028-02-29", Kind::Expense, 850),
            refund_transfer,
            reimbursement,
        ]
        .into_iter(),
    )
    .unwrap();

    let days = core
        .daily_cash_flow(Some("2028-02-01"), Some("2028-02-29"))
        .unwrap();
    assert_eq!(
        days,
        [
            DailyCashFlow {
                date: "2028-02-27".to_owned(),
                cash_flow: CashFlow::default(),
                transfer: 0,
                count: 2,
            },
            DailyCashFlow {
                date: "2028-02-29".to_owned(),
                cash_flow: CashFlow {
                    income: 0,
                    expense: 975,
                    net: -975,
                },
                transfer: 29_900,
                count: 3,
            },
        ]
    );
    for day in days {
        assert_eq!(
            core.cash_flow(Some(&day.date), Some(&day.date)),
            Ok(day.cash_flow)
        );
    }
    assert_eq!(core.daily_cash_flow(None, None).unwrap().len(), 4);
    assert!(core
        .daily_cash_flow(Some("2028-03-01"), Some("2028-02-29"))
        .unwrap()
        .is_empty());
    assert!(core.daily_cash_flow(None, Some("2028-02-30")).is_err());
}

#[test]
fn daily_cash_flow_checks_overflow_without_invalidating_other_ranges() {
    let core = FinanceIndex::build(
        [
            row("2026-01-01", Kind::Income, i64::MAX),
            row("2026-01-01", Kind::Income, 1),
            row("2026-01-02", Kind::Transfer, i64::MAX),
            row("2026-01-02", Kind::Transfer, 1),
            row("2026-01-03", Kind::Expense, 9_007_199_254_740_993),
        ]
        .into_iter(),
    )
    .unwrap();

    assert_eq!(
        core.daily_cash_flow(None, Some("2026-01-01")),
        Err("Cash flow exceeds signed 64-bit range")
    );
    assert_eq!(
        core.daily_cash_flow(Some("2026-01-02"), Some("2026-01-02")),
        Err("Daily transfer total exceeds signed 64-bit range")
    );
    assert_eq!(
        core.cash_flow(Some("2026-01-02"), Some("2026-01-02")),
        Ok(CashFlow::default())
    );
    let days = core.daily_cash_flow(Some("2026-01-03"), None).unwrap();
    assert_eq!(days[0].cash_flow.expense, 9_007_199_254_740_993);
    assert_eq!(days[0].count, 1);
}

#[test]
fn search_matches_nfkc_seven_fields_and_filters_in_input_order() {
    let mut visible = row("2026-01-07", Kind::Expense, 310);
    visible.title = "春のＣＡＦÉ";
    visible.memo = "ｺｰﾋｰ持ち帰り";
    visible.counterparty = "取引相手";
    visible.accounting_subject = "仕訳科目";
    visible.category = "食費";
    visible.account = "財布";
    let mut transfer = row("2026-01-03", Kind::Transfer, 1_000);
    transfer.title = "CAFÉ銀行";
    transfer.destination = "貯蓄口座";
    let mut february = row("2026-02-01", Kind::Expense, 315);
    february.title = "CAFÉ";
    let core = FinanceIndex::build([february, visible, transfer].into_iter()).unwrap();

    assert_eq!(
        core.search("\u{feff}　ＣＡＦÉ ", None, None, None, 0, 10)
            .unwrap(),
        [0, 1, 2]
    );
    for word in ["コーヒー", "取引相手", "仕訳科目", "食費", "財布"] {
        assert_eq!(core.search(word, None, None, None, 0, 10).unwrap(), [1]);
    }
    assert_eq!(
        core.search("貯蓄口座", Some(Kind::Transfer), None, None, 0, 10)
            .unwrap(),
        [2]
    );
    assert_eq!(
        core.search(
            "café",
            Some(Kind::Expense),
            Some("2026-01-01"),
            Some("2026-01-31"),
            0,
            10
        )
        .unwrap(),
        [1]
    );
    assert_eq!(core.search("", None, None, None, 1, 1).unwrap(), [1]);
    assert_eq!(core.search("", None, None, None, 99, 1).unwrap(), []);
    assert_eq!(
        core.search("caféコーヒー", None, None, None, 0, 10)
            .unwrap(),
        []
    );
    assert!(core
        .search("", None, Some("20260101"), None, 0, 10)
        .is_err());
}
