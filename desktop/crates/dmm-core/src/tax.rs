//! 税務。モバイル版 `tax.ts` の年間集計を移植し、PC 版で次を追加した。
//! 月別集計(青色申告決算書向け)、所得税の概算、消費税の概算、簡易仕訳、申告前チェック。
//! 税額は概算です。税制改正に追随するため、控除額などは引数で上書きできます。
use crate::advances::is_own_flow;
use crate::categories::{get_category, income_tax_label};
use crate::format::{deductible_business_amount, js_round, transfer_total_fees};
use crate::types::*;
use std::collections::BTreeMap;

#[derive(Debug, Clone, PartialEq)]
pub struct IncomeLine {
    pub key: IncomeTaxCategory,
    pub amount: f64,
    pub count: usize,
    pub withholding: f64,
}

#[derive(Debug, Clone, PartialEq)]
pub struct SubjectLine {
    pub subject: String,
    pub gross: f64,
    pub deductible: f64,
    pub count: usize,
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct TaxSummary {
    pub total_income: f64,
    pub total_withholding: f64,
    /// 事業所得 + 雑所得 の収入
    pub business_and_misc_income: f64,
    pub total_deductible_expense: f64,
    pub estimated_business_net: f64,
    pub income_by_tax_category: Vec<IncomeLine>,
    pub expense_by_subject: Vec<SubjectLine>,
}

pub fn compute_tax_summary(txs: &[Transaction], custom: Option<&[CategoryDef]>) -> TaxSummary {
    let mut s = TaxSummary::default();
    let mut income: BTreeMap<u8, IncomeLine> = BTreeMap::new();
    let mut subjects: BTreeMap<String, SubjectLine> = BTreeMap::new();
    let mut add_subject = |subject: String, gross: f64, deductible: f64| {
        let e = subjects.entry(subject.clone()).or_insert(SubjectLine { subject, gross: 0.0, deductible: 0.0, count: 0 });
        e.gross += gross;
        e.deductible += deductible;
        e.count += 1;
    };
    for tx in txs.iter().filter(|t| is_own_flow(t)) {
        match tx.kind {
            TransactionType::Income => {
                s.total_income += tx.amount;
                s.total_withholding += tx.withholding_tax.unwrap_or(0.0);
                let key = tx.income_tax_category.unwrap_or(IncomeTaxCategory::Miscellaneous);
                let e = income.entry(key as u8).or_insert(IncomeLine { key, amount: 0.0, count: 0, withholding: 0.0 });
                e.amount += tx.amount;
                e.count += 1;
                e.withholding += tx.withholding_tax.unwrap_or(0.0);
                if matches!(key, IncomeTaxCategory::Business | IncomeTaxCategory::Miscellaneous) {
                    s.business_and_misc_income += tx.amount;
                }
            }
            TransactionType::Expense => {
                let d = deductible_business_amount(tx);
                if d > 0.0 || tx.scope == Some(TransactionScope::Business) {
                    s.total_deductible_expense += d;
                    let subject = tx.accounting_subject.clone()
                        .or_else(|| get_category(&tx.category_id, custom).default_accounting_subject)
                        .unwrap_or_else(|| "雑費".into());
                    add_subject(subject, tx.amount, d);
                }
            }
            TransactionType::Transfer => {
                let fee = transfer_total_fees(tx);
                if tx.scope == Some(TransactionScope::Business) && fee > 0.0 {
                    s.total_deductible_expense += fee;
                    add_subject("支払手数料".into(), fee, fee);
                }
            }
        }
    }
    s.estimated_business_net = s.business_and_misc_income - s.total_deductible_expense;
    s.income_by_tax_category = income.into_values().collect();
    s.income_by_tax_category.sort_by(|a, b| b.amount.partial_cmp(&a.amount).unwrap_or(std::cmp::Ordering::Equal));
    s.expense_by_subject = subjects.into_values().collect();
    s.expense_by_subject.sort_by(|a, b| b.deductible.partial_cmp(&a.deductible).unwrap_or(std::cmp::Ordering::Equal));
    s
}

pub fn income_line_label(l: &IncomeLine) -> &'static str {
    income_tax_label(l.key)
}

// ---------- 月別集計（青色申告決算書の月別売上・経費） ----------

#[derive(Debug, Clone, Default, PartialEq)]
pub struct MonthlyTax {
    pub month: u32,
    pub sales: f64,
    pub expenses: f64,
}

pub fn monthly_business(txs: &[Transaction], year: i32) -> Vec<MonthlyTax> {
    let mut v: Vec<MonthlyTax> = (1..=12).map(|m| MonthlyTax { month: m, ..Default::default() }).collect();
    for tx in txs.iter().filter(|t| is_own_flow(t)) {
        if tx.date.get(..4).and_then(|y| y.parse::<i32>().ok()) != Some(year) {
            continue;
        }
        let Some(m) = tx.date.get(5..7).and_then(|m| m.parse::<usize>().ok()).filter(|m| (1..=12).contains(m)) else { continue };
        let e = &mut v[m - 1];
        match tx.kind {
            TransactionType::Income if matches!(tx.income_tax_category, Some(IncomeTaxCategory::Business)) => e.sales += tx.amount,
            TransactionType::Expense | TransactionType::Transfer => e.expenses += deductible_business_amount(tx),
            _ => {}
        }
    }
    v
}

// ---------- 所得税の概算 ----------

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BlueDeduction {
    None,
    Ten,
    FiftyFive,
    SixtyFive,
}

impl BlueDeduction {
    pub fn amount(self) -> f64 {
        match self { Self::None => 0.0, Self::Ten => 100_000.0, Self::FiftyFive => 550_000.0, Self::SixtyFive => 650_000.0 }
    }
}

/// 令和7・8年分の基礎控除（合計所得金額に応じた概算。税制改正後の値は要確認）。
pub fn basic_deduction(total_income: f64) -> f64 {
    match total_income {
        x if x <= 1_320_000.0 => 950_000.0,
        x if x <= 3_360_000.0 => 880_000.0,
        x if x <= 4_890_000.0 => 680_000.0,
        x if x <= 6_550_000.0 => 630_000.0,
        x if x <= 23_500_000.0 => 580_000.0,
        x if x <= 24_000_000.0 => 480_000.0,
        x if x <= 24_500_000.0 => 320_000.0,
        x if x <= 25_000_000.0 => 160_000.0,
        _ => 0.0,
    }
}

/// 所得税の速算表（復興特別所得税を含まない）。
pub fn income_tax_on(taxable: f64) -> f64 {
    let t = (taxable / 1000.0).floor() * 1000.0;
    let (rate, ded) = match t {
        x if x <= 1_950_000.0 => (0.05, 0.0),
        x if x <= 3_300_000.0 => (0.10, 97_500.0),
        x if x <= 6_950_000.0 => (0.20, 427_500.0),
        x if x <= 9_000_000.0 => (0.23, 636_000.0),
        x if x <= 18_000_000.0 => (0.33, 1_536_000.0),
        x if x <= 40_000_000.0 => (0.40, 2_796_000.0),
        _ => (0.45, 4_796_000.0),
    };
    (t * rate - ded).max(0.0)
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct IncomeTaxEstimate {
    pub business_income: f64,
    pub blue_deduction: f64,
    pub other_income: f64,
    pub total_income: f64,
    pub basic_deduction: f64,
    pub social_insurance: f64,
    pub other_deductions: f64,
    pub taxable_income: f64,
    pub tax: f64,
    pub reconstruction_tax: f64,
    pub total_tax: f64,
    pub withholding: f64,
    /// 正: 納付、負: 還付
    pub balance: f64,
}

pub struct IncomeTaxInput {
    pub business_net: f64,
    pub other_income: f64,
    pub blue: BlueDeduction,
    pub social_insurance: f64,
    pub other_deductions: f64,
    pub withholding: f64,
    /// None なら合計所得に応じて自動
    pub basic_deduction_override: Option<f64>,
}

pub fn estimate_income_tax(i: &IncomeTaxInput) -> IncomeTaxEstimate {
    let blue = i.blue.amount().min(i.business_net.max(0.0));
    let business_income = i.business_net - blue;
    let total_income = business_income + i.other_income;
    let basic = i.basic_deduction_override.unwrap_or_else(|| basic_deduction(total_income));
    let taxable = (total_income - basic - i.social_insurance - i.other_deductions).max(0.0);
    let tax = income_tax_on(taxable);
    let reconstruction = (tax * 0.021).floor();
    let total_tax = ((tax + reconstruction) / 100.0).floor() * 100.0;
    IncomeTaxEstimate {
        business_income, blue_deduction: blue, other_income: i.other_income, total_income, basic_deduction: basic,
        social_insurance: i.social_insurance, other_deductions: i.other_deductions, taxable_income: taxable, tax,
        reconstruction_tax: reconstruction, total_tax, withholding: i.withholding, balance: total_tax - i.withholding,
    }
}

// ---------- 消費税の概算 ----------

#[derive(Debug, Clone, Copy, PartialEq)]
pub enum ConsumptionMethod {
    /// 免税事業者
    Exempt,
    /// 本則課税（売上税額 − 仕入税額）
    General,
    /// 簡易課税。みなし仕入率（第1種 0.9 … 第6種 0.4）
    Simplified(f64),
    /// インボイス登録の2割特例
    TwentyPercent,
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct ConsumptionTaxEstimate {
    pub taxable_sales: f64,
    pub sales_tax: f64,
    pub purchases: f64,
    pub purchase_tax: f64,
    pub payable: f64,
}

/// 税込の事業売上・経費から概算する。経費はすべて課税仕入と仮定する。
pub fn estimate_consumption_tax(gross_sales: f64, gross_expenses: f64, method: ConsumptionMethod) -> ConsumptionTaxEstimate {
    let sales_tax = (gross_sales * 10.0 / 110.0).floor();
    let purchase_tax = (gross_expenses * 10.0 / 110.0).floor();
    let payable = match method {
        ConsumptionMethod::Exempt => 0.0,
        ConsumptionMethod::General => (sales_tax - purchase_tax).max(0.0),
        ConsumptionMethod::Simplified(rate) => (sales_tax * (1.0 - rate)).floor(),
        ConsumptionMethod::TwentyPercent => (sales_tax * 0.2).floor(),
    };
    ConsumptionTaxEstimate { taxable_sales: gross_sales, sales_tax, purchases: gross_expenses, purchase_tax, payable: js_round(payable) }
}

// ---------- 簡易仕訳 ----------

#[derive(Debug, Clone, PartialEq)]
pub struct JournalEntry {
    pub date: String,
    pub debit: String,
    pub credit: String,
    pub amount: f64,
    pub summary: String,
}

fn account_subject(kind: AccountType) -> &'static str {
    match kind {
        AccountType::Cash => "現金",
        AccountType::Credit => "未払金",
        AccountType::Bank | AccountType::Debit | AccountType::Psp | AccountType::ForeignBank => "普通預金",
        AccountType::Emoney => "電子マネー",
        AccountType::Investment => "有価証券",
    }
}

/// 事業の取引から簡易仕訳を作る。私用の口座を使った支出は事業主借、売上の源泉徴収は事業主貸で処理する。
pub fn journal_entries(state: &FinanceState, txs: &[Transaction]) -> Vec<JournalEntry> {
    let accounts: BTreeMap<&str, &Account> = state.accounts.iter().map(|a| (a.id.as_str(), a)).collect();
    let custom = state.custom_categories.as_deref();
    let side = |id: &str, business_use: bool| -> &'static str {
        match accounts.get(id) {
            Some(a) if business_use || a.usage_scope == Some(UsageScope::Business) => account_subject(a.kind),
            _ => "事業主借",
        }
    };
    let mut out = Vec::new();
    let mut sorted: Vec<&Transaction> = txs.iter().filter(|t| is_own_flow(t)).collect();
    sorted.sort_by(|a, b| a.date.cmp(&b.date));
    for tx in sorted {
        let account_is_business = accounts.get(tx.account_id.as_str()).is_some_and(|a| a.usage_scope == Some(UsageScope::Business));
        match tx.kind {
            TransactionType::Income if matches!(tx.income_tax_category, Some(IncomeTaxCategory::Business)) => {
                let wh = tx.withholding_tax.unwrap_or(0.0);
                out.push(JournalEntry { date: tx.date.clone(), debit: side(&tx.account_id, true).into(), credit: "売上高".into(), amount: tx.amount - wh, summary: tx.title.clone() });
                if wh > 0.0 {
                    out.push(JournalEntry { date: tx.date.clone(), debit: "事業主貸".into(), credit: "売上高".into(), amount: wh, summary: format!("{}（源泉徴収）", tx.title) });
                }
            }
            TransactionType::Expense => {
                let d = deductible_business_amount(tx);
                if d <= 0.0 { continue; }
                let subject = tx.accounting_subject.clone().or_else(|| get_category(&tx.category_id, custom).default_accounting_subject).unwrap_or_else(|| "雑費".into());
                let credit = if account_is_business { side(&tx.account_id, true) } else { "事業主借" };
                out.push(JournalEntry { date: tx.date.clone(), debit: subject, credit: credit.into(), amount: d, summary: tx.title.clone() });
            }
            TransactionType::Transfer => {
                let fee = transfer_total_fees(tx);
                if tx.scope == Some(TransactionScope::Business) && fee > 0.0 {
                    out.push(JournalEntry { date: tx.date.clone(), debit: "支払手数料".into(), credit: side(&tx.account_id, true).into(), amount: fee, summary: tx.title.clone() });
                }
            }
            _ => {}
        }
    }
    out
}

pub fn journal_csv(entries: &[JournalEntry]) -> String {
    let esc = |v: &str| format!("\"{}\"", v.replace('"', "\"\""));
    let mut lines = vec!["\"日付\",\"借方科目\",\"貸方科目\",\"金額\",\"摘要\"".to_string()];
    for e in entries {
        lines.push([esc(&e.date), esc(&e.debit), esc(&e.credit), e.amount.to_string(), esc(&e.summary)].join(","));
    }
    format!("\u{FEFF}{}", lines.join("\r\n"))
}

// ---------- 申告前チェック ----------

#[derive(Debug, Clone, PartialEq)]
pub struct TaxIssue {
    pub tx_id: String,
    pub date: String,
    pub title: String,
    pub message: String,
}

/// 事業の取引で、取引先・按分・科目の不足を洗い出す（電子帳簿保存法の検索要件に備える）。
pub fn audit_business(txs: &[Transaction]) -> Vec<TaxIssue> {
    let mut v = Vec::new();
    let mut push = |t: &Transaction, m: &str| v.push(TaxIssue { tx_id: t.id.clone(), date: t.date.clone(), title: t.title.clone(), message: m.into() });
    for t in txs.iter().filter(|t| is_own_flow(t)) {
        let biz = t.scope == Some(TransactionScope::Business);
        let empty = |o: &Option<String>| o.as_deref().map(str::trim).unwrap_or("").is_empty();
        match t.kind {
            TransactionType::Expense if biz => {
                if empty(&t.counterparty) { push(t, "取引先が未入力です"); }
                if empty(&t.accounting_subject) { push(t, "勘定科目が未設定です（カテゴリの既定値で集計されます）"); }
                if t.business_ratio.is_some_and(|r| r > 0.0 && r < 100.0) && empty(&t.memo) { push(t, "按分の根拠メモがありません"); }
            }
            TransactionType::Income if matches!(t.income_tax_category, Some(IncomeTaxCategory::Business)) => {
                if empty(&t.counterparty) { push(t, "売上の取引先が未入力です"); }
            }
            TransactionType::Income if t.income_tax_category.is_none() && t.scope == Some(TransactionScope::Business) => {
                push(t, "所得区分が未設定です（雑所得として集計されます）");
            }
            _ => {}
        }
    }
    v
}

/// 給与所得控除（令和7年分以降の概算。最低65万円）。
pub fn salary_income_deduction(salary: f64) -> f64 {
    match salary {
        x if x <= 1_625_000.0 => 650_000.0,
        x if x <= 1_800_000.0 => x * 0.4 - 100_000.0,
        x if x <= 3_600_000.0 => x * 0.3 + 80_000.0,
        x if x <= 6_600_000.0 => x * 0.2 + 440_000.0,
        x if x <= 8_500_000.0 => x * 0.1 + 1_100_000.0,
        _ => 1_950_000.0,
    }
    .min(salary.max(0.0))
    .floor()
}

/// 簡易課税のみなし仕入率（第1種〜第6種）。
pub const SIMPLIFIED_RATES: [f64; 6] = [0.9, 0.8, 0.7, 0.6, 0.5, 0.4];

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn income_tax_brackets() {
        // 課税所得 195万円まで 5%
        assert_eq!(income_tax_on(1_950_000.0), 97_500.0);
        // 330万円: 10% - 97,500
        assert_eq!(income_tax_on(3_300_000.0), 232_500.0);
        // 1,000円未満は切り捨て
        assert_eq!(income_tax_on(1_000_999.0), 50_000.0);
        assert_eq!(income_tax_on(0.0), 0.0);
    }

    #[test]
    fn estimate_matches_hand_calculation() {
        let e = estimate_income_tax(&IncomeTaxInput {
            business_net: 3_380_000.0, other_income: 0.0, blue: BlueDeduction::SixtyFive,
            social_insurance: 400_000.0, other_deductions: 0.0, withholding: 524_000.0, basic_deduction_override: Some(480_000.0),
        });
        assert_eq!(e.business_income, 2_730_000.0);
        assert_eq!(e.taxable_income, 1_850_000.0);
        assert_eq!(e.tax, 92_500.0);
        assert_eq!(e.reconstruction_tax, 1_942.0);
        assert_eq!(e.total_tax, 94_400.0);
        assert_eq!(e.balance, 94_400.0 - 524_000.0);
    }

    #[test]
    fn blue_deduction_cannot_exceed_income() {
        let e = estimate_income_tax(&IncomeTaxInput {
            business_net: 300_000.0, other_income: 0.0, blue: BlueDeduction::SixtyFive,
            social_insurance: 0.0, other_deductions: 0.0, withholding: 0.0, basic_deduction_override: None,
        });
        assert_eq!(e.blue_deduction, 300_000.0);
        assert_eq!(e.taxable_income, 0.0);
    }

    #[test]
    fn consumption_methods() {
        let g = estimate_consumption_tax(1_100_000.0, 330_000.0, ConsumptionMethod::General);
        assert_eq!((g.sales_tax, g.purchase_tax, g.payable), (100_000.0, 30_000.0, 70_000.0));
        assert_eq!(estimate_consumption_tax(1_100_000.0, 330_000.0, ConsumptionMethod::TwentyPercent).payable, 20_000.0);
        assert_eq!(estimate_consumption_tax(1_100_000.0, 0.0, ConsumptionMethod::Simplified(0.5)).payable, 50_000.0);
        assert_eq!(estimate_consumption_tax(1_100_000.0, 0.0, ConsumptionMethod::Exempt).payable, 0.0);
    }

    #[test]
    fn salary_deduction() {
        assert_eq!(salary_income_deduction(1_000_000.0), 650_000.0);
        assert_eq!(salary_income_deduction(5_000_000.0), 1_440_000.0);
        assert_eq!(salary_income_deduction(10_000_000.0), 1_950_000.0);
        assert_eq!(salary_income_deduction(300_000.0), 300_000.0);
    }

    #[test]
    fn audit_flags_missing_counterparty() {
        let mut t = Transaction::new(TransactionType::Expense, 1000.0, "2026-01-01", "daily", "a", "x");
        t.scope = Some(TransactionScope::Business);
        let issues = audit_business(&[t]);
        assert!(issues.iter().any(|i| i.message.contains("取引先")));
    }
}
