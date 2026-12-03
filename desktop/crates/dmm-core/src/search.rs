use crate::categories::get_category;
use crate::types::*;
use std::collections::HashMap;

/// 全角半角や大文字小文字の違いを無視して比べるための正規化。
pub fn normalize(s: &str) -> String {
    s.chars().map(|c| {
        let c = match c {
            '\u{FF01}'..='\u{FF5E}' => char::from_u32(c as u32 - 0xFEE0).unwrap_or(c),
            '\u{3000}' => ' ',
            _ => c,
        };
        c
    }).collect::<String>().to_lowercase()
}

pub fn search_transactions<'a>(txs: &'a [Transaction], query: &str, custom: Option<&[CategoryDef]>, account_names: &HashMap<String, String>) -> Vec<&'a Transaction> {
    let q = normalize(query.trim());
    if q.is_empty() {
        return txs.iter().collect();
    }
    let acct = |id: &Option<String>| id.as_ref().and_then(|i| account_names.get(i)).map(|n| normalize(n)).unwrap_or_default();
    txs.iter().filter(|t| {
        normalize(&t.title).contains(&q)
            || t.memo.as_ref().is_some_and(|m| normalize(m).contains(&q))
            || t.counterparty.as_ref().is_some_and(|m| normalize(m).contains(&q))
            || t.accounting_subject.as_ref().is_some_and(|m| normalize(m).contains(&q))
            || normalize(&get_category(&t.category_id, custom).name).contains(&q)
            || acct(&Some(t.account_id.clone())).contains(&q)
            || acct(&t.to_account_id).contains(&q)
    }).collect()
}
