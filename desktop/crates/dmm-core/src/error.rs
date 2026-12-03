use thiserror::Error;

#[derive(Debug, Error)]
pub enum CoreError {
    #[error("{0}")]
    Invalid(String),
    #[error("家計データに読み取れない項目があります。")]
    Unreadable,
    #[error("JSON を読み取れません: {0}")]
    Json(#[from] serde_json::Error),
}

pub type Result<T> = std::result::Result<T, CoreError>;

pub fn invalid<T>(msg: &str) -> Result<T> {
    Err(CoreError::Invalid(msg.to_string()))
}
