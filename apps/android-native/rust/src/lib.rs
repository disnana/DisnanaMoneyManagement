#[cfg(feature = "jni")]
mod jni_bridge;
#[cfg(feature = "jni")]
mod wire;

use std::collections::BTreeMap;
use unicode_normalization::UnicodeNormalization;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Kind {
    Income,
    Expense,
    Transfer,
}

#[cfg(feature = "jni")]
impl Kind {
    fn from_wire(code: u8) -> Result<Self, &'static str> {
        match code {
            1 => Ok(Self::Income),
            2 => Ok(Self::Expense),
            3 => Ok(Self::Transfer),
            _ => Err("Unknown transaction type"),
        }
    }
}

pub struct FinanceRow<'a> {
    pub date: &'a str,
    pub kind: Kind,
    pub amount: i64,
    pub transfer_fee: i64,
    pub platform_transfer_fee: i64,
    pub fx_conversion_fee: i64,
    pub advance: bool,
    pub reimbursement: bool,
    pub title: &'a str,
    pub memo: &'a str,
    pub counterparty: &'a str,
    pub accounting_subject: &'a str,
    pub category: &'a str,
    pub account: &'a str,
    pub destination: &'a str,
}

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct CashFlow {
    pub income: i64,
    pub expense: i64,
    pub net: i64,
}

#[derive(Clone, Copy, Default)]
struct Totals {
    income: i128,
    expense: i128,
}

impl Totals {
    fn add(&mut self, row: &FinanceRow<'_>) {
        match row.kind {
            Kind::Income if !row.reimbursement => self.income += i128::from(row.amount),
            Kind::Expense if !row.advance => self.expense += i128::from(row.amount),
            Kind::Transfer => {
                let fees = i128::from(row.transfer_fee)
                    + i128::from(row.platform_transfer_fee)
                    + i128::from(row.fx_conversion_fee);
                if fees > 0 {
                    self.expense += fees;
                }
            }
            _ => {}
        }
    }

    fn difference(self, start: Self) -> Self {
        Self {
            income: self.income - start.income,
            expense: self.expense - start.expense,
        }
    }

    fn checked(self) -> Result<CashFlow, &'static str> {
        fn narrow(value: i128) -> Result<i64, &'static str> {
            value
                .try_into()
                .map_err(|_| "Cash flow exceeds signed 64-bit range")
        }
        Ok(CashFlow {
            income: narrow(self.income)?,
            expense: narrow(self.expense)?,
            net: narrow(self.income - self.expense)?,
        })
    }
}

struct SearchRow {
    date: u32,
    kind: Kind,
    fields: [Box<str>; 7],
}

pub struct FinanceIndex {
    search_rows: Vec<SearchRow>,
    day_totals: Vec<(u32, Totals)>,
}

#[derive(Clone, Copy)]
struct DateRange {
    from: u32,
    through: u32,
}

impl DateRange {
    fn parse(from: Option<&str>, through: Option<&str>) -> Result<Self, &'static str> {
        Ok(Self {
            from: from.map(date_key).transpose()?.unwrap_or(0),
            through: through.map(date_key).transpose()?.unwrap_or(u32::MAX),
        })
    }

    fn contains(self, day: u32) -> bool {
        self.from <= day && day <= self.through
    }
}

fn date_key(date: &str) -> Result<u32, &'static str> {
    let bytes = date.as_bytes();
    let invalid = "Expected date as YYYY-MM-DD";
    if bytes.len() != 10 || bytes[4] != b'-' || bytes[7] != b'-' {
        return Err(invalid);
    }
    let digits = |slice: &[u8]| {
        slice.iter().try_fold(0, |value, &byte| {
            if byte.is_ascii_digit() {
                Ok(value * 10 + u32::from(byte - b'0'))
            } else {
                Err(invalid)
            }
        })
    };
    let year = digits(&bytes[..4])?;
    let month = digits(&bytes[5..7])?;
    let day = digits(&bytes[8..])?;
    let max_day = match month {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 if year % 4 == 0 && (year % 100 != 0 || year % 400 == 0) => 29,
        2 => 28,
        _ => return Err(invalid),
    };
    if day == 0 || day > max_day {
        return Err(invalid);
    }
    Ok(year * 10_000 + month * 100 + day)
}

fn normalize(value: &str) -> String {
    if value.is_ascii() {
        value.to_ascii_lowercase()
    } else {
        value.nfkc().collect::<String>().to_lowercase()
    }
}

// String.trim's whitespace set differs from Rust's Unicode whitespace set.
fn search_whitespace(value: char) -> bool {
    matches!(
        value,
        '\u{0009}'..='\u{000d}'
            | '\u{0020}'
            | '\u{00a0}'
            | '\u{1680}'
            | '\u{2000}'..='\u{200a}'
            | '\u{2028}'
            | '\u{2029}'
            | '\u{202f}'
            | '\u{205f}'
            | '\u{3000}'
            | '\u{feff}'
    )
}

impl FinanceIndex {
    pub fn build<'a>(rows: impl Iterator<Item = FinanceRow<'a>>) -> Result<Self, &'static str> {
        Self::try_build(rows.map(Ok))
    }

    fn try_build<'a>(
        rows: impl Iterator<Item = Result<FinanceRow<'a>, &'static str>>,
    ) -> Result<Self, &'static str> {
        let mut prepared = Vec::new();
        let mut totals_by_date = BTreeMap::<u32, Totals>::new();
        for row in rows {
            let row = row?;
            let date = date_key(row.date)?;
            totals_by_date.entry(date).or_default().add(&row);
            let fields = [
                row.title,
                row.memo,
                row.counterparty,
                row.accounting_subject,
                row.category,
                row.account,
                row.destination,
            ]
            .map(|value| normalize(value).into_boxed_str());
            prepared.push(SearchRow {
                date,
                kind: row.kind,
                fields,
            });
        }
        let mut cumulative = Totals::default();
        let day_totals = totals_by_date
            .into_iter()
            .map(|(date, totals)| {
                cumulative.income += totals.income;
                cumulative.expense += totals.expense;
                (date, cumulative)
            })
            .collect();
        Ok(Self {
            search_rows: prepared,
            day_totals,
        })
    }

    pub fn cash_flow(
        &self,
        from: Option<&str>,
        through: Option<&str>,
    ) -> Result<CashFlow, &'static str> {
        let range = DateRange::parse(from, through)?;
        if range.from > range.through {
            return Ok(CashFlow::default());
        }
        let start = self
            .day_totals
            .partition_point(|(date, _)| *date < range.from);
        let end = self
            .day_totals
            .partition_point(|(date, _)| *date <= range.through);
        let prior = |index: usize| {
            index
                .checked_sub(1)
                .map(|index| self.day_totals[index].1)
                .unwrap_or_default()
        };
        prior(end).difference(prior(start)).checked()
    }

    /// The caller supplies ledger-visible rows and their resolved category and account labels.
    /// Positions refer to that input ordering, including when a date range limits the candidates.
    pub fn search(
        &self,
        query: &str,
        kind: Option<Kind>,
        from: Option<&str>,
        through: Option<&str>,
        offset: usize,
        limit: usize,
    ) -> Result<Vec<usize>, &'static str> {
        let range = DateRange::parse(from, through)?;
        let query = normalize(query.trim_matches(search_whitespace));
        Ok(self
            .search_rows
            .iter()
            .enumerate()
            .filter(|(_, row)| {
                range.contains(row.date)
                    && kind.is_none_or(|expected| expected == row.kind)
                    && (query.is_empty() || row.fields.iter().any(|field| field.contains(&query)))
            })
            .skip(offset)
            .take(limit)
            .map(|(index, _)| index)
            .collect())
    }
}
