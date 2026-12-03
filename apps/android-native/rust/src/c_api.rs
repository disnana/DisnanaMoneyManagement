use crate::{snapshots, wire, Kind};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::{ptr, slice, str};

const MAX_PACKET_BYTES: usize = 32 * 1024 * 1024;

fn ffi<T>(failure: T, operation: impl FnOnce() -> Result<T, &'static str>) -> T {
    catch_unwind(AssertUnwindSafe(operation))
        .ok()
        .and_then(Result::ok)
        .unwrap_or(failure)
}

unsafe fn bytes<'a>(pointer: *const u8, length: usize) -> Result<&'a [u8], &'static str> {
    if length == 0 {
        return Ok(&[]);
    }
    if pointer.is_null() || length > MAX_PACKET_BYTES {
        return Err("Invalid native finance input buffer");
    }
    Ok(unsafe { slice::from_raw_parts(pointer, length) })
}

unsafe fn text<'a>(pointer: *const u8, length: usize) -> Result<&'a str, &'static str> {
    str::from_utf8(unsafe { bytes(pointer, length)? }).map_err(|_| "Invalid native finance text")
}

fn provided(value: &str) -> Option<&str> {
    (!value.is_empty()).then_some(value)
}

// C callers provide readable input ranges and writable output storage for the duration of each call.
#[no_mangle]
pub unsafe extern "C" fn mane_finance_open(packet: *const u8, length: usize) -> i64 {
    ffi(0, || snapshots::insert(wire::build(unsafe { bytes(packet, length)? })?))
}

#[no_mangle]
pub extern "C" fn mane_finance_close(handle: i64) {
    ffi((), || snapshots::remove(handle));
}

#[no_mangle]
pub unsafe extern "C" fn mane_finance_cash_flow(
    handle: i64,
    from: *const u8,
    from_len: usize,
    through: *const u8,
    through_len: usize,
    out: *mut i64,
) -> bool {
    ffi(false, || {
        if out.is_null() {
            return Err("Missing native finance output buffer");
        }
        let from = unsafe { text(from, from_len)? };
        let through = unsafe { text(through, through_len)? };
        let flow = snapshots::get(handle)?.cash_flow(provided(from), provided(through))?;
        unsafe { ptr::copy_nonoverlapping([flow.income, flow.expense, flow.net].as_ptr(), out, 3) };
        Ok(true)
    })
}

#[no_mangle]
pub unsafe extern "C" fn mane_finance_search(
    handle: i64,
    query: *const u8,
    query_len: usize,
    kind: u8,
    from: *const u8,
    from_len: usize,
    through: *const u8,
    through_len: usize,
    offset: u32,
    limit: u32,
    out_len: *mut usize,
) -> *mut u32 {
    ffi(ptr::null_mut(), || {
        if out_len.is_null() {
            return Err("Missing native finance result count");
        }
        let query = unsafe { text(query, query_len)? };
        let from = unsafe { text(from, from_len)? };
        let through = unsafe { text(through, through_len)? };
        let kind = (kind != 0).then(|| Kind::from_wire(kind)).transpose()?;
        let rows = snapshots::get(handle)?.search(
            query,
            kind,
            provided(from),
            provided(through),
            offset as usize,
            limit as usize,
        )?;
        let rows = rows
            .into_iter()
            .map(|row| u32::try_from(row).map_err(|_| "Native finance position exceeds 32 bits"))
            .collect::<Result<Box<[_]>, _>>()?;
        unsafe { out_len.write(rows.len()) };
        Ok(Box::into_raw(rows).cast::<u32>())
    })
}

// C callers return each successful search result once, along with its original count.
#[no_mangle]
pub unsafe extern "C" fn mane_finance_search_free(rows: *mut u32, length: usize) {
    if !rows.is_null() {
        unsafe { drop(Box::from_raw(ptr::slice_from_raw_parts_mut(rows, length))) };
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn c_bridge_opens_queries_and_releases_an_empty_snapshot() {
        let packet = b"MFI2\0\0\0\0";
        let handle = unsafe { mane_finance_open(packet.as_ptr(), packet.len()) };
        assert_ne!(handle, 0);
        let mut totals = [1, 2, 3];
        assert!(unsafe {
            mane_finance_cash_flow(handle, ptr::null(), 0, ptr::null(), 0, totals.as_mut_ptr())
        });
        assert_eq!(totals, [0, 0, 0]);
        let mut length = 99;
        let rows = unsafe {
            mane_finance_search(handle, ptr::null(), 0, 0, ptr::null(), 0, ptr::null(), 0, 0, 1, &mut length)
        };
        assert!(!rows.is_null());
        assert_eq!(length, 0);
        unsafe { mane_finance_search_free(rows, length) };
        mane_finance_close(handle);
        assert!(!unsafe {
            mane_finance_cash_flow(handle, ptr::null(), 0, ptr::null(), 0, totals.as_mut_ptr())
        });
    }
}
