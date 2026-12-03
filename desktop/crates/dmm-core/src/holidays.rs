use std::collections::HashMap;
use std::sync::OnceLock;

static DATA: &str = include_str!("../data/japanese_holidays.json");

fn table() -> &'static HashMap<String, String> {
    static T: OnceLock<HashMap<String, String>> = OnceLock::new();
    T.get_or_init(|| serde_json::from_str(DATA).unwrap_or_default())
}

/// 内閣府の祝日データ（1955–2027）から祝日名を返す。
pub fn japanese_holiday(date: &str) -> Option<&'static str> {
    table().get(date).map(String::as_str)
}
