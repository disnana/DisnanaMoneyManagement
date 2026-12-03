use crate::{FinanceIndex, FinanceRow, Kind};

const MAGIC: [u8; 4] = *b"MFI1";
const NORMALIZED_MAGIC: [u8; 4] = *b"MFI2";
const MIN_ROW_SIZE: usize = 4 * 8 + 2 + 8 * 4;

struct Reader<'a> {
    remaining: &'a [u8],
}

impl<'a> Reader<'a> {
    fn take(&mut self, length: usize) -> Result<&'a [u8], &'static str> {
        let (bytes, rest) = self
            .remaining
            .split_at_checked(length)
            .ok_or("Finance packet ended unexpectedly")?;
        self.remaining = rest;
        Ok(bytes)
    }

    fn integer<const LENGTH: usize>(&mut self) -> Result<[u8; LENGTH], &'static str> {
        self.take(LENGTH)?
            .try_into()
            .map_err(|_| "Finance packet number has an invalid size")
    }

    fn text(&mut self) -> Result<&'a str, &'static str> {
        let length = u32::from_be_bytes(self.integer()?) as usize;
        std::str::from_utf8(self.take(length)?).map_err(|_| "Finance packet text is not UTF-8")
    }

    fn row(&mut self) -> Result<FinanceRow<'a>, &'static str> {
        let kind = Kind::from_wire(self.take(1)?[0])?;
        let flags = self.take(1)?[0];
        if flags & !3 != 0 {
            return Err("Finance packet contains unsupported flags");
        }
        Ok(FinanceRow {
            kind,
            advance: flags & 1 != 0,
            reimbursement: flags & 2 != 0,
            amount: i64::from_be_bytes(self.integer()?),
            transfer_fee: i64::from_be_bytes(self.integer()?),
            platform_transfer_fee: i64::from_be_bytes(self.integer()?),
            fx_conversion_fee: i64::from_be_bytes(self.integer()?),
            date: self.text()?,
            title: self.text()?,
            memo: self.text()?,
            counterparty: self.text()?,
            accounting_subject: self.text()?,
            category: self.text()?,
            account: self.text()?,
            destination: self.text()?,
        })
    }
}

pub(crate) fn build(packet: &[u8]) -> Result<FinanceIndex, &'static str> {
    let mut reader = Reader { remaining: packet };
    let version = reader.take(MAGIC.len())?;
    let normalized_by_caller = match version {
        version if version == MAGIC => false,
        version if version == NORMALIZED_MAGIC => true,
        _ => return Err("Unsupported finance packet version"),
    };
    let count = u32::from_be_bytes(reader.integer()?) as usize;
    if count > reader.remaining.len() / MIN_ROW_SIZE {
        return Err("Finance packet row count is invalid");
    }
    let index = FinanceIndex::try_build((0..count).map(|_| reader.row()), normalized_by_caller)?;
    if !reader.remaining.is_empty() {
        return Err("Unexpected data after finance packet");
    }
    Ok(index)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::CashFlow;

    fn packet() -> Vec<u8> {
        let mut bytes = MAGIC.to_vec();
        bytes.extend_from_slice(&1u32.to_be_bytes());
        bytes.extend_from_slice(&[2, 0]);
        for amount in [9_007_199_254_740_993, 0, 0, 0] {
            bytes.extend_from_slice(&i64::to_be_bytes(amount));
        }
        for text in ["2026-10-01", "合成レシート", "", "", "", "食費", "", ""] {
            bytes.extend_from_slice(&(text.len() as u32).to_be_bytes());
            bytes.extend_from_slice(text.as_bytes());
        }
        bytes
    }

    #[test]
    fn wire_preserves_exact_amounts_and_non_ascii_labels() {
        let index = build(&packet()).unwrap();
        assert_eq!(
            index.cash_flow(None, None),
            Ok(CashFlow {
                income: 0,
                expense: 9_007_199_254_740_993,
                net: -9_007_199_254_740_993
            })
        );
        assert_eq!(
            index.search("レシート", None, None, None, 0, 10).unwrap(),
            [0]
        );
    }

    #[test]
    fn rejects_truncated_invalid_and_trailing_packets() {
        let bytes = packet();
        for length in 0..bytes.len() {
            assert!(
                build(&bytes[..length]).is_err(),
                "accepted prefix of {length} bytes"
            );
        }
        let mut padded = bytes.clone();
        padded.push(0);
        assert!(build(&padded).is_err());
        let mut invalid = bytes;
        invalid[8] = 255;
        assert!(build(&invalid).is_err());
        invalid[8] = 2;
        invalid[10 + 32 + 4] = 255; // First date byte.
        assert!(build(&invalid).is_err());
    }

    #[test]
    fn mfi2_preserves_the_js_normalized_query_and_labels() {
        let mut bytes = packet();
        bytes[..4].copy_from_slice(&NORMALIZED_MAGIC);
        let index = build(&bytes).unwrap();
        assert_eq!(index.search("レシート", None, None, None, 0, 10).unwrap(), [0]);
        assert!(index.search(" レシート", None, None, None, 0, 10).unwrap().is_empty());
    }
}
