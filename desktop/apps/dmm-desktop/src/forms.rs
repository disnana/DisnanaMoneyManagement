//! 汎用フォームの Rust 側モデル。Slint 側は `FormField` の一覧を描画するだけで、入力値はここで保持する。
use crate::FormField;
use slint::{ModelRc, SharedString, VecModel};

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum FieldKind {
    Text = 0,
    Combo = 1,
    Check = 2,
    Note = 3,
}

#[derive(Clone, Debug)]
pub struct Field {
    pub key: &'static str,
    pub label: String,
    pub kind: FieldKind,
    pub text: String,
    pub options: Vec<String>,
    /// combo の各選択肢に対応する ID
    pub ids: Vec<String>,
    pub index: usize,
    pub checked: bool,
    pub hint: String,
}

impl Field {
    fn base(key: &'static str, label: &str, kind: FieldKind) -> Self {
        Field { key, label: label.into(), kind, text: String::new(), options: vec![], ids: vec![], index: 0, checked: false, hint: String::new() }
    }
    pub fn text(key: &'static str, label: &str, value: impl Into<String>, hint: &str) -> Self {
        Field { text: value.into(), hint: hint.into(), ..Self::base(key, label, FieldKind::Text) }
    }
    pub fn combo(key: &'static str, label: &str, options: Vec<String>, index: usize) -> Self {
        let ids = options.clone();
        Field { ids, options, index, ..Self::base(key, label, FieldKind::Combo) }
    }
    pub fn combo_ids(key: &'static str, label: &str, items: Vec<(String, String)>, selected_id: Option<&str>) -> Self {
        let index = selected_id.and_then(|s| items.iter().position(|(id, _)| id == s)).unwrap_or(0);
        let (ids, options): (Vec<_>, Vec<_>) = items.into_iter().unzip();
        Field { ids, options, index, ..Self::base(key, label, FieldKind::Combo) }
    }
    pub fn check(key: &'static str, label: &str, checked: bool) -> Self {
        Field { checked, ..Self::base(key, label, FieldKind::Check) }
    }
    pub fn note(text: impl Into<String>) -> Self {
        Field { text: text.into(), ..Self::base("", "", FieldKind::Note) }
    }
    fn to_slint(&self) -> FormField {
        FormField {
            label: SharedString::from(self.label.as_str()),
            kind: self.kind as i32,
            text: SharedString::from(self.text.as_str()),
            options: ModelRc::new(VecModel::from(self.options.iter().map(|s| SharedString::from(s.as_str())).collect::<Vec<_>>())),
            index: self.index as i32,
            checked: self.checked,
            hint: SharedString::from(self.hint.as_str()),
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub enum FormKind {
    Tx { id: Option<String> },
    Account { id: Option<String> },
    Budget { category: Option<String> },
    Goal { id: Option<String> },
    Purchase { id: Option<String> },
    Recurring { id: Option<String> },
    Reimburse { id: String },
    Ledger { id: Option<String> },
    Category,
    TaxParams,
    MonemyAccount,
    MonemyConfirm,
    RestoreConfirm,
    ClearConfirm,
    SampleConfirm,
}

#[derive(Clone, Debug)]
pub struct Form {
    pub kind: FormKind,
    pub title: String,
    pub fields: Vec<Field>,
    pub submit_text: String,
    pub can_delete: bool,
    pub delete_text: String,
    pub error: String,
}

impl Form {
    pub fn new(kind: FormKind, title: &str, fields: Vec<Field>) -> Self {
        Form { kind, title: title.into(), fields, submit_text: "保存".into(), can_delete: false, delete_text: "削除".into(), error: String::new() }
    }
    pub fn field(&self, key: &str) -> Option<&Field> {
        self.fields.iter().find(|f| f.key == key)
    }
    pub fn field_mut(&mut self, key: &str) -> Option<&mut Field> {
        self.fields.iter_mut().find(|f| f.key == key)
    }
    pub fn text(&self, key: &str) -> String {
        self.field(key).map(|f| f.text.trim().to_string()).unwrap_or_default()
    }
    pub fn checked(&self, key: &str) -> bool {
        self.field(key).is_some_and(|f| f.checked)
    }
    pub fn index(&self, key: &str) -> usize {
        self.field(key).map(|f| f.index).unwrap_or(0)
    }
    /// combo で選ばれている ID
    pub fn selected(&self, key: &str) -> Option<String> {
        let f = self.field(key)?;
        f.ids.get(f.index).cloned()
    }
    pub fn slint_fields(&self) -> ModelRc<FormField> {
        ModelRc::new(VecModel::from(self.fields.iter().map(Field::to_slint).collect::<Vec<_>>()))
    }
}
