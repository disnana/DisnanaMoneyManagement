use crate::types::*;

pub struct CurrencyMeta {
    pub code: CurrencyCode,
    pub symbol: &'static str,
    pub code_str: &'static str,
    pub label: &'static str,
    pub default_rate: f64,
}

pub fn currency_meta(c: CurrencyCode) -> CurrencyMeta {
    match c {
        CurrencyCode::Jpy => CurrencyMeta { code: c, symbol: "¥", code_str: "JPY", label: "JPY (日本円)", default_rate: 1.0 },
        CurrencyCode::Usd => CurrencyMeta { code: c, symbol: "$", code_str: "USD", label: "USD (米ドル)", default_rate: 152.0 },
        CurrencyCode::Eur => CurrencyMeta { code: c, symbol: "€", code_str: "EUR", label: "EUR (ユーロ)", default_rate: 165.0 },
        CurrencyCode::Gbp => CurrencyMeta { code: c, symbol: "£", code_str: "GBP", label: "GBP (英ポンド)", default_rate: 194.0 },
        CurrencyCode::Aud => CurrencyMeta { code: c, symbol: "A$", code_str: "AUD", label: "AUD (豪ドル)", default_rate: 100.0 },
    }
}

fn cat(id: &str, name: &str, kind: CategoryKind, color: &str, subject: Option<&str>) -> CategoryDef {
    CategoryDef {
        id: id.into(),
        name: name.into(),
        kind,
        color: color.into(),
        icon: None,
        memo: None,
        default_accounting_subject: subject.map(Into::into),
    }
}

pub fn expense_categories() -> Vec<CategoryDef> {
    use CategoryKind::Expense as E;
    vec![
        cat("food", "食費", E, "#0F766E", Some("福利厚生費")),
        cat("dining", "外食・カフェ・会議", E, "#0284C7", Some("会議費")),
        cat("daily", "日用品・消耗品", E, "#4F46E5", Some("消耗品費")),
        cat("housing", "住居費・家賃", E, "#334155", Some("地代家賃")),
        cat("utilities", "水道・光熱・通信", E, "#D97706", Some("通信費")),
        cat("transport", "交通費・移動", E, "#059669", Some("旅費交通費")),
        cat("hobby", "趣味・娯楽・交際", E, "#7C3AED", Some("接待交際費")),
        cat("clothing", "衣服・美容", E, "#DB2777", Some("雑費")),
        cat("medical", "医療・保険", E, "#DC2626", Some("損害保険料")),
        cat("education", "書籍・ソフト・研修", E, "#2563EB", Some("新聞図書費")),
        cat("business_ops", "業務委託・広告・手数料", E, "#0D9488", Some("支払手数料")),
        cat("other_expense", "その他支出", E, "#64748B", Some("雑費")),
    ]
}

pub fn income_categories() -> Vec<CategoryDef> {
    use CategoryKind::Income as I;
    vec![
        cat("salary", "給与・賞与", I, "#059669", None),
        cat("side_income", "事業・フリーランス売上", I, "#0F766E", None),
        cat("misc_income", "雑収入・ポイント・ギフト", I, "#D97706", None),
        cat("investment_income", "配当・利息・売却益", I, "#0284C7", None),
        cat("other_income", "臨時収入・その他", I, "#64748B", None),
    ]
}

pub fn transfer_category() -> CategoryDef {
    cat("transfer", "口座振替", CategoryKind::Transfer, "#475569", None)
}

pub fn all_categories() -> Vec<CategoryDef> {
    let mut v = expense_categories();
    v.extend(income_categories());
    v.push(transfer_category());
    v
}

pub fn get_category(id: &str, custom: Option<&[CategoryDef]>) -> CategoryDef {
    if let Some(c) = custom.and_then(|c| c.iter().find(|c| c.id == id)) {
        return c.clone();
    }
    all_categories().into_iter().find(|c| c.id == id).unwrap_or_else(|| cat(id, "未分類", CategoryKind::Expense, "#64748B", None))
}

/// 並び順・非表示・独自カテゴリを反映した、入力画面用のカテゴリ一覧。
pub fn ordered_categories(kind: CategoryKind, custom: Option<&[CategoryDef]>, order: Option<&[String]>, hidden: Option<&[String]>) -> Vec<CategoryDef> {
    let mut entries: Vec<CategoryDef> = if kind == CategoryKind::Income { income_categories() } else { expense_categories() };
    for c in custom.unwrap_or(&[]) {
        if c.kind == kind {
            if let Some(slot) = entries.iter_mut().find(|e| e.id == c.id) {
                *slot = c.clone();
            } else {
                entries.push(c.clone());
            }
        }
    }
    entries.retain(|e| !hidden.unwrap_or(&[]).contains(&e.id));
    let mut result = Vec::new();
    for id in order.unwrap_or(&[]) {
        if let Some(pos) = entries.iter().position(|e| &e.id == id) {
            result.push(entries.remove(pos));
        }
    }
    result.extend(entries);
    result
}

pub fn account_type_label(t: AccountType) -> &'static str {
    match t {
        AccountType::Bank => "銀行口座",
        AccountType::Psp => "決済サービス (Stripe等)",
        AccountType::ForeignBank => "外貨・海外受取口座",
        AccountType::Credit => "クレジットカード",
        AccountType::Debit => "デビットカード",
        AccountType::Cash => "現金・財布",
        AccountType::Emoney => "電子マネー・QR",
        AccountType::Investment => "証券・貯蓄口座",
    }
}

pub const ACCOUNT_TYPES: [AccountType; 8] = [
    AccountType::Bank, AccountType::Psp, AccountType::ForeignBank, AccountType::Credit,
    AccountType::Debit, AccountType::Cash, AccountType::Emoney, AccountType::Investment,
];

pub fn usage_label(s: UsageScope) -> &'static str {
    match s {
        UsageScope::Personal => "個人用",
        UsageScope::Household => "家庭用",
        UsageScope::Business => "業務用",
    }
}

pub fn receipt_method_label(m: ReceiptMethod) -> &'static str {
    match m {
        ReceiptMethod::BankTransfer => "銀行振込",
        ReceiptMethod::StripePayout => "Stripe経由・為替入金",
        ReceiptMethod::ForeignFx => "外貨プラットフォーム受取",
        ReceiptMethod::Cash => "現金",
        ReceiptMethod::AmazonGift => "Amazonギフト券",
        ReceiptMethod::OtherGift => "その他ギフト券・商品券",
        ReceiptMethod::Points => "ポイント・電子残高付与",
        ReceiptMethod::Crypto => "暗号資産",
        ReceiptMethod::Other => "その他（現物支給・謝礼等）",
    }
}

pub fn income_tax_label(c: IncomeTaxCategory) -> &'static str {
    match c {
        IncomeTaxCategory::Salary => "給与所得",
        IncomeTaxCategory::Business => "事業所得",
        IncomeTaxCategory::Miscellaneous => "雑所得",
        IncomeTaxCategory::Dividend => "配当・利子所得",
        IncomeTaxCategory::Temporary => "一時所得",
        IncomeTaxCategory::NonTaxable => "非課税・贈与等",
    }
}

pub const ACCOUNTING_SUBJECTS: [&str; 14] = [
    "消耗品費", "通信費", "旅費交通費", "地代家賃", "水道光熱費", "接待交際費", "会議費",
    "新聞図書費", "外注費", "広告宣伝費", "支払手数料", "損害保険料", "租税公課", "雑費",
];
