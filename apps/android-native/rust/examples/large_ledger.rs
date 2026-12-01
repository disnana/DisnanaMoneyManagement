use mane_finance::{FinanceIndex, FinanceRow, Kind};
use std::hint::black_box;
use std::time::{Duration, Instant};

fn elapsed<T>(operation: impl FnOnce() -> T) -> (T, Duration) {
    let start = Instant::now();
    let value = operation();
    (value, start.elapsed())
}

fn main() {
    let count: usize = std::env::args()
        .nth(1)
        .map(|arg| arg.parse().expect("row count must be an integer"))
        .unwrap_or(100_000);
    assert!(count > 0);
    let titles: Vec<_> = (0..count)
        .map(|index| {
            if index % 101 == 0 {
                format!("コーヒー領収書 {index}")
            } else {
                format!("スーパーマーケット明細 {index}")
            }
        })
        .collect();
    let dates: Vec<_> = (1..=12)
        .map(|month| format!("2026-{month:02}-01"))
        .collect();
    let (index, build_elapsed) = elapsed(|| {
        FinanceIndex::build(titles.iter().enumerate().map(|(i, title)| FinanceRow {
            date: &dates[i % dates.len()],
            kind: if i % 3 == 0 {
                Kind::Income
            } else {
                Kind::Expense
            },
            amount: (i % 30_000 + 1) as i64,
            transfer_fee: 0,
            platform_transfer_fee: 0,
            fx_conversion_fee: 0,
            advance: i % 83 == 0,
            reimbursement: i % 109 == 0,
            title,
            memo: "月次の取引",
            counterparty: "",
            accounting_subject: "",
            category: "サンプルカテゴリ",
            account: "銀行口座",
            destination: "",
        }))
        .unwrap()
    });

    let (matches, search_elapsed) = elapsed(|| {
        black_box(
            index
                .search(black_box("ｺｰﾋｰ"), None, None, None, 0, usize::MAX)
                .unwrap(),
        )
    });
    assert_eq!(matches.len(), count.div_ceil(101));
    let mut searches = Vec::new();
    let mut aggregates = Vec::new();
    for _ in 0..11 {
        searches.push(
            elapsed(|| {
                black_box(
                    index
                        .search(black_box("ｺｰﾋｰ"), None, None, None, 0, usize::MAX)
                        .unwrap(),
                )
            })
            .1,
        );
        aggregates.push(
            elapsed(|| {
                black_box(
                    index
                        .cash_flow(black_box(Some("2026-06-01")), black_box(Some("2026-06-30")))
                        .unwrap(),
                )
            })
            .1,
        );
    }
    searches.sort_unstable();
    aggregates.sort_unstable();
    println!("rows={count} matching_rows={}", matches.len());
    println!("build_ms={:.3}", build_elapsed.as_secs_f64() * 1000.0);
    println!(
        "first_full_search_ms={:.3}",
        search_elapsed.as_secs_f64() * 1000.0
    );
    println!(
        "warm_full_search_median_ms={:.3}",
        searches[5].as_secs_f64() * 1000.0
    );
    println!(
        "warm_month_flow_median_us={:.3}",
        aggregates[5].as_secs_f64() * 1_000_000.0
    );
}
