//! DMM コア: モバイル版 `packages/core` の Rust 移植。UI・保存先に依存しない純粋なロジック。
pub mod advances;
pub mod categories;
pub mod credit_card;
pub mod error;
pub mod format;
pub mod holidays;
pub mod ledgers;
pub mod metrics;
pub mod monemy;
pub mod ops;
pub mod planning;
pub mod purchase_plan;
pub mod search;
pub mod state;
pub mod tax;
pub mod types;
pub mod sample;

pub use error::{CoreError, Result};
pub use types::*;
