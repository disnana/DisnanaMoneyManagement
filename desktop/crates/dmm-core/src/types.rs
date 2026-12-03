//! `packages/core/src/types/finance.ts` の Rust 版。JSON の形はモバイル・Web 版と完全に同じ（camelCase）。
//! 金額は JS の number と同じ挙動にするため f64 で持つ（表示時に丸める）。
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};
use std::collections::BTreeMap;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum TransactionType {
    Expense,
    Income,
    Transfer,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AccountType {
    Bank,
    Psp,
    ForeignBank,
    Credit,
    Debit,
    Cash,
    Emoney,
    Investment,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum UsageScope {
    Personal,
    Business,
    Household,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum TransactionScope {
    Personal,
    Business,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ReceiptMethod {
    BankTransfer,
    StripePayout,
    ForeignFx,
    Cash,
    AmazonGift,
    OtherGift,
    Points,
    Crypto,
    Other,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum IncomeTaxCategory {
    Salary,
    Business,
    Miscellaneous,
    Dividend,
    Temporary,
    NonTaxable,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "UPPERCASE")]
pub enum CurrencyCode {
    Jpy,
    Usd,
    Eur,
    Gbp,
    Aud,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum CategoryKind {
    Expense,
    Income,
    Transfer,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Ledger {
    pub id: String,
    pub name: String,
    pub kind: UsageScope,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub icon: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub color: Option<String>,
    /// 年(文字列) -> 免税額（円）
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub tax_exemptions: Option<BTreeMap<String, f64>>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CategoryDef {
    pub id: String,
    pub name: String,
    #[serde(rename = "type")]
    pub kind: CategoryKind,
    pub color: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub icon: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub memo: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub default_accounting_subject: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Account {
    pub id: String,
    pub name: String,
    #[serde(rename = "type")]
    pub kind: AccountType,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub usage_scope: Option<UsageScope>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub ledger_id: Option<String>,
    #[serde(default)]
    pub initial_balance: f64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub currency: Option<CurrencyCode>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub fx_rate_to_jpy: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub institution: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub note: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub closing_day: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub payment_day: Option<f64>,
    /// 1: 翌月払い, 2: 翌々月払い
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub payment_month_offset: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub payment_warning_days: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub confirmed_billings: Option<BTreeMap<String, f64>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub credit_limit: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub linked_bank_account_id: Option<String>,
    #[serde(flatten)]
    pub extra: Map<String, Value>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AdvanceInfo {
    #[serde(rename = "for", default)]
    pub for_whom: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reimbursed_at: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reimbursement_tx_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MonemySource {
    pub account_id: String,
    pub fingerprint: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Transaction {
    pub id: String,
    #[serde(rename = "type")]
    pub kind: TransactionType,
    #[serde(default)]
    pub amount: f64,
    pub date: String,
    #[serde(default)]
    pub category_id: String,
    pub account_id: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub to_account_id: Option<String>,
    pub title: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub memo: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub recurring_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub monemy_source: Option<MonemySource>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub transfer_fee: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub point_used: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub scope: Option<TransactionScope>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub ledger_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub business_ratio: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub accounting_subject: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub counterparty: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub receipt_method: Option<ReceiptMethod>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub income_tax_category: Option<IncomeTaxCategory>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub withholding_tax: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub is_prepayment: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub target_billing_month: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub foreign_currency: Option<CurrencyCode>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub foreign_gross_amount: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub fx_rate: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub platform_transfer_fee: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub fx_conversion_fee: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub net_jpy_amount: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub settlement_group_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub advance: Option<AdvanceInfo>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reimbursement_of: Option<String>,
    /// 画像添付など、このアプリが理解しない項目はそのまま保持して書き戻す。
    #[serde(flatten)]
    pub extra: Map<String, Value>,
}

impl Transaction {
    /// 必須項目だけを埋めた新規取引。
    pub fn new(kind: TransactionType, amount: f64, date: &str, category_id: &str, account_id: &str, title: &str) -> Self {
        Transaction {
            id: String::new(),
            kind,
            amount,
            date: date.to_string(),
            category_id: category_id.to_string(),
            account_id: account_id.to_string(),
            title: title.to_string(),
            to_account_id: None,
            memo: None,
            recurring_id: None,
            monemy_source: None,
            transfer_fee: None,
            point_used: None,
            scope: None,
            ledger_id: None,
            business_ratio: None,
            accounting_subject: None,
            counterparty: None,
            receipt_method: None,
            income_tax_category: None,
            withholding_tax: None,
            is_prepayment: None,
            target_billing_month: None,
            foreign_currency: None,
            foreign_gross_amount: None,
            fx_rate: None,
            platform_transfer_fee: None,
            fx_conversion_fee: None,
            net_jpy_amount: None,
            settlement_group_id: None,
            advance: None,
            reimbursement_of: None,
            extra: Map::new(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Budget {
    pub category_id: String,
    #[serde(default)]
    pub monthly_limit: f64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub ledger_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RecurringItem {
    pub id: String,
    pub title: String,
    #[serde(rename = "type")]
    pub kind: TransactionType,
    #[serde(default)]
    pub amount: f64,
    pub category_id: String,
    pub account_id: String,
    #[serde(default)]
    pub day_of_month: f64,
    #[serde(default = "yes")]
    pub is_active: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub scope: Option<TransactionScope>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub accounting_subject: Option<String>,
}
fn yes() -> bool {
    true
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SavingsGoal {
    pub id: String,
    pub title: String,
    #[serde(default)]
    pub target_amount: f64,
    #[serde(default)]
    pub current_amount: f64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub target_date: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub monthly_contribution: Option<f64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub ledger_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub note: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ForeignPurchasePrice {
    pub currency: CurrencyCode,
    pub amount: f64,
    pub yen_per_unit: f64,
    #[serde(rename = "feeJPY", default)]
    pub fee_jpy: f64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum PurchaseStatus {
    Candidate,
    Confirmed,
    Purchased,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Installment {
    pub count: f64,
    pub annual_rate_pct: f64,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PurchaseCandidate {
    pub id: String,
    pub title: String,
    pub category_id: String,
    #[serde(default)]
    pub amount: f64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub foreign_price: Option<ForeignPurchasePrice>,
    pub month: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub ledger_id: Option<String>,
    /// 1 = 今すぐ / 2 = そのうち / 3 = いつか
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub priority: Option<u8>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub note: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub url: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub installment: Option<Installment>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub status: Option<PurchaseStatus>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub planned_date: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub account_id: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub purchased_at: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CategoryOrder {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub expense: Option<Vec<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub income: Option<Vec<String>>,
}

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FinanceState {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub custom_categories: Option<Vec<CategoryDef>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub category_order: Option<CategoryOrder>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub hidden_category_ids: Option<Vec<String>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub ledgers: Option<Vec<Ledger>>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub ledger_order: Option<Vec<String>>,
    pub accounts: Vec<Account>,
    pub transactions: Vec<Transaction>,
    #[serde(default)]
    pub budgets: Vec<Budget>,
    #[serde(default)]
    pub recurring_items: Vec<RecurringItem>,
    #[serde(default)]
    pub savings_goals: Vec<SavingsGoal>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub purchase_candidates: Option<Vec<PurchaseCandidate>>,
    /// 未知のトップレベル項目（将来のバージョンや同期用メタデータ）をそのまま保持する。
    #[serde(flatten)]
    pub extra: Map<String, Value>,
}
