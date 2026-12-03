//! OS 依存の処理（保存先・ファイルダイアログ・フォルダを開く）。Windows では標準のダイアログを使う。
use std::path::{Path, PathBuf};

pub fn data_dir() -> PathBuf {
    if let Some(p) = std::env::var_os("DMM_DATA_DIR") {
        return PathBuf::from(p);
    }
    if cfg!(windows) {
        if let Some(p) = std::env::var_os("APPDATA") {
            return PathBuf::from(p).join("Disnana Money Management");
        }
    }
    let base = std::env::var_os("XDG_DATA_HOME").map(PathBuf::from)
        .or_else(|| std::env::var_os("HOME").map(|h| PathBuf::from(h).join(".local/share")))
        .unwrap_or_else(|| PathBuf::from("."));
    base.join("disnana-money-management")
}

pub trait Platform {
    /// 保存ダイアログを出して書き込む。キャンセルは Ok(None)。
    fn save_file(&self, suggested: &str, filter_name: &str, ext: &str, data: &[u8]) -> Result<Option<PathBuf>, String>;
    /// 開くダイアログでテキストファイルを読む。キャンセルは Ok(None)。
    fn open_text(&self, filter_name: &str, exts: &[&str]) -> Result<Option<(PathBuf, String)>, String>;
    fn open_folder(&self, path: &Path);
}

#[cfg(windows)]
pub struct NativePlatform;

#[cfg(windows)]
impl Platform for NativePlatform {
    fn save_file(&self, suggested: &str, filter_name: &str, ext: &str, data: &[u8]) -> Result<Option<PathBuf>, String> {
        let Some(path) = rfd::FileDialog::new().set_file_name(suggested).add_filter(filter_name, &[ext]).save_file() else { return Ok(None) };
        std::fs::write(&path, data).map_err(|e| format!("ファイルを保存できませんでした: {e}"))?;
        Ok(Some(path))
    }
    fn open_text(&self, filter_name: &str, exts: &[&str]) -> Result<Option<(PathBuf, String)>, String> {
        let Some(path) = rfd::FileDialog::new().add_filter(filter_name, exts).pick_file() else { return Ok(None) };
        let bytes = std::fs::read(&path).map_err(|e| format!("ファイルを読み込めませんでした: {e}"))?;
        let text = String::from_utf8(bytes).map_err(|_| "UTF-8 のファイルを選択してください。".to_string())?;
        Ok(Some((path, text)))
    }
    fn open_folder(&self, path: &Path) {
        let _ = std::process::Command::new("explorer").arg(path).spawn();
    }
}

/// Windows 以外（開発・テスト用）。ダイアログは出さず、データフォルダの `exports` に書き出す。
pub struct FilePlatform {
    pub dir: PathBuf,
    pub import: std::cell::RefCell<Option<(PathBuf, String)>>,
}

impl FilePlatform {
    pub fn new(dir: PathBuf) -> Self {
        FilePlatform { dir, import: Default::default() }
    }
}

impl Platform for FilePlatform {
    fn save_file(&self, suggested: &str, _: &str, _: &str, data: &[u8]) -> Result<Option<PathBuf>, String> {
        let dir = self.dir.join("exports");
        std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
        let path = dir.join(suggested);
        std::fs::write(&path, data).map_err(|e| e.to_string())?;
        Ok(Some(path))
    }
    fn open_text(&self, _: &str, _: &[&str]) -> Result<Option<(PathBuf, String)>, String> {
        Ok(self.import.borrow_mut().take())
    }
    fn open_folder(&self, _: &Path) {}
}

pub fn native() -> Box<dyn Platform> {
    #[cfg(windows)]
    {
        Box::new(NativePlatform)
    }
    #[cfg(not(windows))]
    {
        Box::new(FilePlatform::new(data_dir()))
    }
}
