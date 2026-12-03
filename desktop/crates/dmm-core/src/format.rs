use crate::categories::*;
use crate::types::*;
use chrono::{Datelike, Local, NaiveDate};

/// 3桁区切り（ja-JP の Intl.NumberFormat と同じ）。
pub fn group_digits(n: i64) -> String {
    let s = n.unsigned_abs().to_string();
    let mut out = String::new();
    for (i, ch) in s.chars().enumerate() {
        if i > 0 && (s.len() - i) % 3 == 0 {
            out.push(',');
        }
        out.push(ch);
    }
    out
}

/// JS の Math.round（0.5 は正の無限大方向）。
pub fn js_round(x: f64) -> f64 {
    (x + 0.5).floor()
}

pub fn format_jpy(amount: f64) -> String {
    let abs = js_round(amount.abs()) as i64;
    let f = group_digits(abs);
    if amount < 0.0 { format!("-¥{f}") } else { format!("¥{f}") }
}

pub fn format_signed_jpy(amount: f64, kind: TransactionType) -> String {
    let f = group_digits(js_round(amount.abs()) as i64);
    match kind {
        TransactionType::Income => format!("+¥{f}"),
        TransactionType::Expense => format!("-¥{f}"),
        TransactionType::Transfer => format!("¥{f}"),
    }
}

pub fn format_foreign(amount: f64, c: CurrencyCode) -> String {
    let m = currency_meta(c);
    let digits = if c == CurrencyCode::Jpy { 0 } else { 2 };
    let body = format!("{:.*}", digits, amount.abs());
    let (int, frac) = match body.split_once('.') { Some((i, f)) => (i.to_string(), Some(f.to_string())), None => (body, None) };
    let int = group_digits(int.parse::<i64>().unwrap_or(0));
    let num = frac.map(|f| format!("{int}.{f}")).unwrap_or(int);
    format!("{}{}{} {}", if amount < 0.0 { "-" } else { "" }, m.symbol, num, m.code_str)
}

pub fn parse_ymd(s: &str) -> Option<NaiveDate> {
    NaiveDate::parse_from_str(s, "%Y-%m-%d").ok()
}

pub fn month_label(key: &str) -> String {
    match key.split_once('-').and_then(|(y, m)| Some((y.parse::<i32>().ok()?, m.parse::<u32>().ok()?))) {
        Some((y, m)) if y > 0 && m > 0 => format!("{y}年{m}月"),
        _ => key.to_string(),
    }
}

pub fn weekday_ja(d: NaiveDate) -> &'static str {
    ["月", "火", "水", "木", "金", "土", "日"][d.weekday().num_days_from_monday() as usize]
}

pub fn short_date(s: &str) -> String {
    match parse_ymd(s) {
        Some(d) => format!("{}/{} ({})", d.month(), d.day(), weekday_ja(d)),
        None => s.to_string(),
    }
}

pub fn full_date(s: &str) -> String {
    match parse_ymd(s) {
        Some(d) => format!("{}年{}月{}日", d.year(), d.month(), d.day()),
        None => s.to_string(),
    }
}

pub fn day_label(day: Option<f64>) -> String {
    match day {
        Some(d) if d > 0.0 && d < 31.0 => format!("{}日", d as i64),
        _ => "月末".into(),
    }
}

pub fn shift_month(key: &str, delta: i32) -> String {
    let mut it = key.split('-');
    let y: i32 = it.next().and_then(|v| v.parse().ok()).unwrap_or(1970);
    let m: i32 = it.next().and_then(|v| v.parse().ok()).unwrap_or(1);
    let idx = y * 12 + (m - 1) + delta;
    format!("{:04}-{:02}", idx.div_euclid(12), idx.rem_euclid(12) + 1)
}

pub fn recent_months(end: &str, count: i32) -> Vec<String> {
    (0..count).rev().map(|i| shift_month(end, -i)).collect()
}

pub fn today_string() -> String {
    Local::now().format("%Y-%m-%d").to_string()
}

pub fn current_month_key() -> String {
    Local::now().format("%Y-%m").to_string()
}

pub fn days_in_month(year: i32, month: u32) -> u32 {
    let (ny, nm) = if month == 12 { (year + 1, 1) } else { (year, month + 1) };
    NaiveDate::from_ymd_opt(ny, nm, 1).and_then(|d| d.pred_opt()).map(|d| d.day()).unwrap_or(30)
}

pub fn effective_outflow(tx: &Transaction) -> f64 {
    let point = tx.point_used.unwrap_or(0.0);
    if tx.kind == TransactionType::Expense || (tx.kind == TransactionType::Transfer && point > 0.0) {
        (tx.amount - point).max(0.0)
    } else {
        tx.amount
    }
}

pub fn transfer_total_fees(tx: &Transaction) -> f64 {
    if tx.kind != TransactionType::Transfer {
        return 0.0;
    }
    tx.transfer_fee.unwrap_or(0.0) + tx.platform_transfer_fee.unwrap_or(0.0) + tx.fx_conversion_fee.unwrap_or(0.0)
}

pub fn deductible_business_amount(tx: &Transaction) -> f64 {
    if tx.kind == TransactionType::Transfer && tx.scope == Some(TransactionScope::Business) {
        return transfer_total_fees(tx);
    }
    if tx.kind != TransactionType::Expense {
        return 0.0;
    }
    let ratio = tx.business_ratio.unwrap_or(if tx.scope == Some(TransactionScope::Business) { 100.0 } else { 0.0 });
    if ratio <= 0.0 { 0.0 } else { js_round(tx.amount * (ratio / 100.0)) }
}

fn num(v: f64) -> String {
    if v.fract() == 0.0 && v.abs() < 1e15 { format!("{}", v as i64) } else { format!("{v}") }
}

/// UTF-8 BOM + CRLF の CSV。Excel でそのまま開ける。
pub fn build_transactions_csv(txs: &[Transaction], account_names: &std::collections::HashMap<String, String>, custom: Option<&[CategoryDef]>) -> String {
    let header = [
        "日付", "種別", "区分(個人/事業)", "タイトル", "カテゴリ", "勘定科目", "取引先・支払元", "出金/入金元口座", "振替先口座",
        "金額(円)", "ポイント充当(円)", "実支払・請求額(円)", "振替手数料(円)", "第1段階移行手数料(円)", "第2段階為替・Stripe手数料(円)",
        "銀行純入金額(円)", "外貨通貨", "外貨額面", "適用為替レート", "家事按分率(%)", "事業経費算入額(円)", "所得区分", "受取形態",
        "源泉徴収税額(円)", "メモ",
    ];
    let esc = |v: &str| format!("\"{}\"", v.replace('"', "\"\""));
    let mut lines = vec![header.iter().map(|h| esc(h)).collect::<Vec<_>>().join(",")];
    for tx in txs {
        let net = effective_outflow(tx);
        let ratio = tx.business_ratio.unwrap_or(if tx.scope == Some(TransactionScope::Business) { 100.0 } else { 0.0 });
        let is_exp = tx.kind == TransactionType::Expense;
        let acct = |id: &str| account_names.get(id).cloned().unwrap_or_else(|| "不明な口座".into());
        let cells = vec![
            tx.date.clone(),
            match tx.kind { TransactionType::Expense => "支出", TransactionType::Income => "収入", TransactionType::Transfer => "振替" }.into(),
            if tx.scope == Some(TransactionScope::Business) { "事業・経費" } else { "プライベート" }.into(),
            tx.title.clone(),
            get_category(&tx.category_id, custom).name,
            tx.accounting_subject.clone().unwrap_or_default(),
            tx.counterparty.clone().unwrap_or_default(),
            acct(&tx.account_id),
            tx.to_account_id.as_deref().map(acct).unwrap_or_default(),
            num(if is_exp { -tx.amount } else { tx.amount }),
            num(tx.point_used.unwrap_or(0.0)),
            num(if is_exp { -net } else { net }),
            num(tx.transfer_fee.unwrap_or(0.0)),
            num(tx.platform_transfer_fee.unwrap_or(0.0)),
            num(tx.fx_conversion_fee.unwrap_or(0.0)),
            tx.net_jpy_amount.map(num).unwrap_or_default(),
            tx.foreign_currency.map(|c| currency_meta(c).code_str.to_string()).unwrap_or_default(),
            tx.foreign_gross_amount.map(num).unwrap_or_default(),
            tx.fx_rate.map(num).unwrap_or_default(),
            num(ratio),
            num(deductible_business_amount(tx)),
            tx.income_tax_category.map(|c| income_tax_label(c).to_string()).unwrap_or_default(),
            tx.receipt_method.map(|m| receipt_method_label(m).to_string()).unwrap_or_default(),
            num(tx.withholding_tax.unwrap_or(0.0)),
            tx.memo.clone().unwrap_or_default(),
        ];
        lines.push(cells.iter().map(|c| esc(c)).collect::<Vec<_>>().join(","));
    }
    format!("\u{FEFF}{}", lines.join("\r\n"))
}
