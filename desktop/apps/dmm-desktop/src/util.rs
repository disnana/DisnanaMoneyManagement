use chrono::NaiveDate;
use slint::Color;

/// 全角数字・カンマ・円記号を許して数値にする（"１２,３４５円" → 12345）。
pub fn parse_amount(s: &str) -> Option<f64> {
    let cleaned: String = s
        .chars()
        .map(|c| match c {
            '０'..='９' => char::from_u32(c as u32 - 0xFEE0).unwrap_or(c),
            '．' => '.',
            '－' | '−' | '―' => '-',
            _ => c,
        })
        .filter(|c| !matches!(c, ',' | '，' | '¥' | '￥' | '円' | ' ' | '　'))
        .collect();
    if cleaned.is_empty() {
        return None;
    }
    cleaned.parse::<f64>().ok().filter(|v| v.is_finite())
}

/// `2026-12-03` / `2026/12/3` / `2026年12月3日` を `YYYY-MM-DD` にする。
pub fn parse_date(s: &str) -> Option<String> {
    let s: String = s
        .trim()
        .chars()
        .map(|c| match c {
            '０'..='９' => char::from_u32(c as u32 - 0xFEE0).unwrap_or(c),
            '/' | '年' | '月' | '.' => '-',
            '日' => ' ',
            _ => c,
        })
        .collect();
    let parts: Vec<&str> = s.trim().split('-').filter(|p| !p.is_empty()).collect();
    if parts.len() != 3 {
        return None;
    }
    let (y, m, d) = (parts[0].trim().parse().ok()?, parts[1].trim().parse().ok()?, parts[2].trim().parse().ok()?);
    NaiveDate::from_ymd_opt(y, m, d).map(|d| d.format("%Y-%m-%d").to_string())
}

pub fn color(hex: &str) -> Color {
    let h = hex.trim_start_matches('#');
    if h.len() == 6 {
        if let (Ok(r), Ok(g), Ok(b)) = (u8::from_str_radix(&h[0..2], 16), u8::from_str_radix(&h[2..4], 16), u8::from_str_radix(&h[4..6], 16)) {
            return Color::from_rgb_u8(r, g, b);
        }
    }
    Color::from_rgb_u8(0x64, 0x74, 0x8B)
}

pub fn pct(r: f64) -> String {
    format!("{:.0}%", r * 100.0)
}

pub fn opt(s: &str) -> Option<String> {
    let t = s.trim();
    (!t.is_empty()).then(|| t.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn amounts_and_dates() {
        assert_eq!(parse_amount("１２,３４５円"), Some(12345.0));
        assert_eq!(parse_amount("¥1,000.5"), Some(1000.5));
        assert_eq!(parse_amount(""), None);
        assert_eq!(parse_amount("abc"), None);
        assert_eq!(parse_date("2026/12/3").as_deref(), Some("2026-12-03"));
        assert_eq!(parse_date("2026年2月30日"), None);
        assert_eq!(parse_date("２０２６-０１-０５").as_deref(), Some("2026-01-05"));
    }
}
