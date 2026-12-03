//! このアプリだけの設定（テーマ・最後に開いた元帳・税の前提）。家計データ本体とは別ファイル `settings.json`。
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use std::path::PathBuf;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(default)]
pub struct TaxParams {
    /// 0: なし 1: 10万円 2: 55万円 3: 65万円
    pub blue: usize,
    pub social_insurance: f64,
    pub other_deductions: f64,
    pub basic_override: Option<f64>,
    /// 0: 免税 1: 本則 2: 簡易 3: 2割特例
    pub method: usize,
    /// 簡易課税の事業区分 0..5（第1種〜第6種）
    pub simplified_type: usize,
}

impl Default for TaxParams {
    fn default() -> Self {
        TaxParams { blue: 3, social_insurance: 0.0, other_deductions: 0.0, basic_override: None, method: 0, simplified_type: 4 }
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct Settings {
    pub dark: Option<bool>,
    pub ledger: Option<String>,
    pub tax: BTreeMap<String, TaxParams>,
}

impl Settings {
    pub fn path(dir: &std::path::Path) -> PathBuf {
        dir.join("settings.json")
    }
    pub fn load(dir: &std::path::Path) -> Self {
        std::fs::read_to_string(Self::path(dir)).ok().and_then(|s| serde_json::from_str(&s).ok()).unwrap_or_default()
    }
    pub fn save(&self, dir: &std::path::Path) {
        let _ = std::fs::create_dir_all(dir);
        if let Ok(json) = serde_json::to_string_pretty(self) {
            let _ = std::fs::write(Self::path(dir), json);
        }
    }
    pub fn tax_for(&self, year: i32) -> TaxParams {
        self.tax.get(&year.to_string()).cloned().unwrap_or_default()
    }
}
