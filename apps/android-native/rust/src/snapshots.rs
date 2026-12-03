use crate::FinanceIndex;
use std::collections::HashMap;
use std::sync::{Arc, Mutex, MutexGuard, OnceLock};

#[derive(Default)]
struct Snapshots {
    next_id: i64,
    indexes: HashMap<i64, Arc<FinanceIndex>>,
}

static SNAPSHOTS: OnceLock<Mutex<Snapshots>> = OnceLock::new();

fn registry() -> Result<MutexGuard<'static, Snapshots>, &'static str> {
    SNAPSHOTS
        .get_or_init(Mutex::default)
        .lock()
        .map_err(|_| "Native finance index lock failed")
}

pub(crate) fn insert(index: FinanceIndex) -> Result<i64, &'static str> {
    let mut registry = registry()?;
    let id = registry
        .next_id
        .checked_add(1)
        .ok_or("Native finance handle range exhausted")?;
    registry.next_id = id;
    registry.indexes.insert(id, Arc::new(index));
    Ok(id)
}

pub(crate) fn get(id: i64) -> Result<Arc<FinanceIndex>, &'static str> {
    registry()?
        .indexes
        .get(&id)
        .cloned()
        .ok_or("Native finance index is closed")
}

pub(crate) fn remove(id: i64) -> Result<(), &'static str> {
    let removed = registry()?.indexes.remove(&id);
    drop(removed);
    Ok(())
}
