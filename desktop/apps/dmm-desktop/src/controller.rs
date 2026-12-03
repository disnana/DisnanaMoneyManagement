//! アプリの状態と操作。UI のコールバックはすべてここへ集まる。
use crate::forms::{Field, Form, FormKind};
use crate::platform::{data_dir, Platform};
use crate::settings::{Settings, TaxParams};
use crate::util::{parse_amount, parse_date};
use crate::{App, Data};
use dmm_core::categories::*;
use dmm_core::format::*;
use dmm_core::ledgers::*;
use dmm_core::monemy::*;
use dmm_core::ops::*;
use dmm_core::purchase_plan::*;
use dmm_core::state::*;
use dmm_core::tax::*;
use dmm_core::*;
use dmm_store::Store;
use slint::{ComponentHandle, Weak};
use std::cell::RefCell;
use std::path::PathBuf;
use std::rc::Rc;

/// 表示の大きさの選択肢。None は画面の広さに合わせて自動。
pub const SCALES: [(&str, Option<f32>); 9] = [("自動（画面に合わせる）", None), ("80%", Some(0.8)), ("90%", Some(0.9)), ("100%", Some(1.0)), ("110%", Some(1.1)), ("125%", Some(1.25)), ("150%", Some(1.5)), ("175%", Some(1.75)), ("200%", Some(2.0))];

pub struct Ctl {
    pub base_scale: Option<f32>,
    pub applied_scale: f32,
    pub ui: Weak<App>,
    pub state: FinanceState,
    pub store: Option<Store>,
    pub dir: PathBuf,
    pub platform: Box<dyn Platform>,
    pub settings: Settings,
    pub undo: Vec<FinanceState>,
    pub redo: Vec<FinanceState>,
    pub view: i32,
    pub month: String,
    pub ledger: Option<String>,
    pub search: String,
    pub sel_tx: Option<String>,
    pub sel_account: Option<String>,
    pub tax_year: i32,
    pub notice: String,
    pub form: Option<Form>,
    pending_rows: Vec<MonemyRow>,
    pending_plan: Option<MonemyPlan>,
    pending_restore: Option<FinanceState>,
}

type Res<T> = std::result::Result<T, String>;
fn e<E: std::fmt::Display>(err: E) -> String {
    err.to_string()
}
fn opt(s: String) -> Option<String> {
    if s.is_empty() { None } else { Some(s) }
}
const KINDS: [TransactionType; 3] = [TransactionType::Expense, TransactionType::Income, TransactionType::Transfer];
const ACCOUNT_KINDS: [AccountType; 8] = [AccountType::Bank, AccountType::Psp, AccountType::ForeignBank, AccountType::Credit, AccountType::Debit, AccountType::Cash, AccountType::Emoney, AccountType::Investment];
const USAGES: [UsageScope; 3] = [UsageScope::Personal, UsageScope::Household, UsageScope::Business];
const TAX_CATS: [IncomeTaxCategory; 6] = [IncomeTaxCategory::Salary, IncomeTaxCategory::Business, IncomeTaxCategory::Miscellaneous, IncomeTaxCategory::Dividend, IncomeTaxCategory::Temporary, IncomeTaxCategory::NonTaxable];

fn strs(v: &[&str]) -> Vec<String> {
    v.iter().map(|s| s.to_string()).collect()
}

impl Ctl {
    pub fn new(ui: Weak<App>, state: FinanceState, store: Option<Store>, dir: PathBuf, platform: Box<dyn Platform>) -> Self {
        let settings = Settings::load(&dir);
        let month = current_month_key();
        let ledger = settings.ledger.clone().filter(|id| state.ledgers.iter().flatten().any(|l| &l.id == id));
        let tax_year = month[..4].parse().unwrap_or(2026);
        Ctl { base_scale: None, applied_scale: 0.0, ui, state, store, dir, platform, settings, undo: vec![], redo: vec![], view: 0, month, ledger, search: String::new(), sel_tx: None, sel_account: None, tax_year, notice: String::new(), form: None, pending_rows: vec![], pending_plan: None, pending_restore: None }
    }

    // ---------- 表示の大きさ ----------
    /// OS の拡大率 × 選択した倍率（自動のときはウィンドウの広さから決める）を適用する。
    pub fn apply_scale(&mut self) {
        let Some(ui) = self.ui.upgrade() else { return };
        let win = ui.window();
        let base = *self.base_scale.get_or_insert_with(|| win.scale_factor().max(0.5));
        let width_at_base = win.size().width as f32 / base;
        let factor = match SCALES.get(self.settings.ui_scale).and_then(|s| s.1) {
            Some(f) => f,
            None => ((width_at_base / 1500.0).clamp(1.0, 1.5) * 20.0).round() / 20.0,
        };
        let target = base * factor;
        if (target - self.applied_scale).abs() > 0.001 {
            self.applied_scale = target;
            win.dispatch_event(slint::platform::WindowEvent::ScaleFactorChanged { scale_factor: target });
        }
    }
    pub fn scale_info(&self) -> String {
        match self.base_scale {
            Some(b) => format!("現在の倍率: {:.0}%（OS の設定 {:.0}% × {:.2}）", self.applied_scale * 100.0, b * 100.0, if b > 0.0 { self.applied_scale / b } else { 1.0 }),
            None => String::new(),
        }
    }

    // ---------- 保存と履歴 ----------
    fn persist(&mut self) {
        if let Some(store) = self.store.as_mut() {
            if let Err(err) = store.save(&self.state) {
                self.notice = format!("保存できませんでした: {err}");
            }
        }
    }

    fn mutate(&mut self, done: &str, f: impl FnOnce(&mut FinanceState) -> Res<()>) -> bool {
        let mut next = self.state.clone();
        match f(&mut next) {
            Err(m) => {
                self.notice = m;
                false
            }
            Ok(()) => {
                self.undo.push(std::mem::replace(&mut self.state, next));
                if self.undo.len() > 50 { self.undo.remove(0); }
                self.redo.clear();
                self.persist();
                self.notice = done.to_string();
                true
            }
        }
    }

    pub fn do_undo(&mut self) {
        if let Some(prev) = self.undo.pop() {
            self.redo.push(std::mem::replace(&mut self.state, prev));
            self.persist();
            self.notice = "元に戻しました".into();
        }
    }
    pub fn do_redo(&mut self) {
        if let Some(next) = self.redo.pop() {
            self.undo.push(std::mem::replace(&mut self.state, next));
            self.persist();
            self.notice = "やり直しました".into();
        }
    }

    pub fn navigate(&mut self, v: i32) {
        self.view = v;
        self.notice.clear();
    }
    pub fn shift(&mut self, d: i32) {
        self.month = shift_month(&self.month, d);
    }
    pub fn set_ledger(&mut self, index: usize) {
        self.ledger = self.ledger_choices().get(index).and_then(|(id, _)| id.clone());
        self.settings.ledger = self.ledger.clone();
        self.settings.save(&self.dir);
        self.sel_tx = None;
        self.sel_account = None;
    }
    pub fn set_dark(&mut self, dark: bool) {
        self.settings.dark = Some(dark);
        self.settings.save(&self.dir);
    }

    // ---------- 共通の選択肢 ----------
    fn scoped_accounts(&self) -> Vec<(String, String)> {
        let list: Vec<_> = self.state.accounts.iter().filter(|a| self.ledger.is_none() || account_ledger(a, &get_ledgers(&self.state)).id == self.ledger.clone().unwrap_or_default()).collect();
        let list = if list.is_empty() { self.state.accounts.iter().collect() } else { list };
        list.iter().map(|a| (a.id.clone(), a.name.clone())).collect()
    }
    fn all_accounts(&self) -> Vec<(String, String)> {
        self.state.accounts.iter().map(|a| (a.id.clone(), a.name.clone())).collect()
    }
    fn category_choices(&self, kind: TransactionType) -> Vec<(String, String)> {
        let ck = if kind == TransactionType::Income { CategoryKind::Income } else { CategoryKind::Expense };
        let order = self.state.category_order.as_ref().and_then(|o| if ck == CategoryKind::Income { o.income.as_deref() } else { o.expense.as_deref() });
        ordered_categories(ck, self.state.custom_categories.as_deref(), order, self.state.hidden_category_ids.as_deref()).into_iter().map(|c| (c.id, c.name)).collect()
    }
    fn ledger_options(&self) -> Vec<(String, String)> {
        ordered_ledgers(&self.state).into_iter().map(|l| (l.id, l.name)).collect()
    }

    // ---------- ダッシュボードからの操作 ----------
    pub fn dash_action(&mut self, id: &str) {
        let mut it = id.splitn(3, ':');
        let (kind, a, b) = (it.next().unwrap_or(""), it.next().unwrap_or(""), it.next().unwrap_or(""));
        let tab = |c: &Ctl, set: &dyn Fn(&Data, i32), v: &str| {
            if let (Some(ui), Ok(n)) = (c.ui.upgrade(), v.parse::<i32>()) { set(&ui.global::<Data>(), n); }
        };
        match kind {
            "nav" => {
                self.view = a.parse().unwrap_or(0);
                if self.view == 4 { tab(self, &|d, n| d.set_plan_tab(n), b); }
                if self.view == 5 { tab(self, &|d, n| d.set_tax_tab(n), b); }
            }
            "acct" => { self.view = 2; self.sel_account = Some(a.to_string()); }
            "budget" => { self.view = 4; tab(self, &|d, n| d.set_plan_tab(n), "0"); }
            "cat" => { self.view = 1; self.search = a.to_string(); self.sel_tx = None; if let Some(ui) = self.ui.upgrade() { ui.global::<Data>().set_search_text(a.into()); } }
            "new" => { self.new_tx(); if a == "income" { self.form_combo(0, 1); } }
            "rec" => {
                let month = self.month.clone();
                let ids: Vec<String> = self.state.recurring_items.iter().filter(|r| r.is_active && !self.recorded_this_month(&r.id)).map(|r| r.id.clone()).collect();
                if ids.is_empty() { self.notice = "今月まだ記録していない定期項目はありません".into(); return; }
                let n = ids.len();
                self.mutate(&format!("定期項目 {n} 件を今月の取引として記録しました"), |s| { for id in &ids { record_recurring_for_month(s, id, &month).map_err(e)?; } Ok(()) });
            }
            _ => {}
        }
    }

    // ---------- 取引 ----------
    fn tx_fields(&self, d: &TxDraft) -> Vec<Field> {
        let mut f = vec![
            Field::combo("kind", "種類", strs(&["支出", "収入", "振替"]), d.kind),
            Field::text("date", "日付", d.date.clone(), "2026-12-03"),
            Field::text("amount", "金額（円）", d.amount.clone(), "例: 1,200"),
            Field::text("title", "内容", d.title.clone(), "店名・摘要"),
        ];
        let kind = KINDS[d.kind.min(2)];
        if kind == TransactionType::Transfer {
            f.push(Field::combo_ids("account", "振替元", self.all_accounts(), Some(&d.account)));
            f.push(Field::combo_ids("to", "振替先", self.all_accounts(), Some(&d.to)));
            f.push(Field::text("fee", "手数料（円）", d.fee.clone(), "任意"));
        } else {
            f.push(Field::combo_ids("category", "カテゴリ", self.category_choices(kind), Some(&d.category)));
            f.push(Field::combo_ids("account", if kind == TransactionType::Income { "入金先" } else { "支払い口座" }, self.scoped_accounts_with(&d.account), Some(&d.account)));
            if kind == TransactionType::Expense {
                f.push(Field::text("point", "ポイント充当（円）", d.point.clone(), "任意"));
            }
            f.push(Field::check("business", "事業用（経費に含める）", d.business));
            if d.business {
                f.push(Field::text("ratio", "事業割合（%）", d.ratio.clone(), "家事按分。100 = 全額"));
                let mut subjects = vec!["自動（カテゴリから）".to_string()];
                subjects.extend(ACCOUNTING_SUBJECTS.iter().map(|s| s.to_string()));
                f.push(Field::combo("subject", "勘定科目", subjects, d.subject));
                f.push(Field::text("counterparty", "取引先", d.counterparty.clone(), "任意"));
            }
            if kind == TransactionType::Income {
                let mut cats = vec!["指定なし".to_string()];
                cats.extend(TAX_CATS.iter().map(|c| income_tax_label(*c).to_string()));
                f.push(Field::combo("tax_cat", "所得区分", cats, d.tax_cat));
                f.push(Field::text("withholding", "源泉徴収税額（円）", d.withholding.clone(), "任意"));
                if !d.business && d.tax_cat == 0 { f.push(Field::note("事業・副業の売上は「事業用」にチェックし、所得区分を選ぶと税務画面に反映されます。")); }
            } else {
                f.push(Field::text("advance", "立替先", d.advance.clone(), "誰かの分を立て替えた場合のみ"));
            }
        }
        f.push(Field::text("memo", "メモ", d.memo.clone(), "任意"));
        f
    }
    fn scoped_accounts_with(&self, current: &str) -> Vec<(String, String)> {
        let mut v = self.scoped_accounts();
        if !current.is_empty() && !v.iter().any(|(id, _)| id == current) {
            if let Some(a) = self.state.accounts.iter().find(|a| a.id == current) { v.push((a.id.clone(), a.name.clone())); }
        }
        v
    }
    fn draft_default(&self) -> TxDraft {
        let today = today_string();
        let date = if today.starts_with(&self.month) { today } else { format!("{}-01", self.month) };
        let accts = self.scoped_accounts();
        let account = accts.first().map(|a| a.0.clone()).unwrap_or_default();
        let kind = TransactionType::Expense;
        TxDraft { kind: 0, date, category: self.category_choices(kind).first().map(|c| c.0.clone()).unwrap_or_default(), to: accts.get(1).or(accts.first()).map(|a| a.0.clone()).unwrap_or_default(), account, ratio: "100".into(), ..Default::default() }
    }
    fn draft_from_tx(&self, t: &Transaction) -> TxDraft {
        TxDraft {
            kind: KINDS.iter().position(|k| *k == t.kind).unwrap_or(0),
            date: t.date.clone(), amount: format_plain(t.amount), title: t.title.clone(),
            category: t.category_id.clone(), account: t.account_id.clone(), to: t.to_account_id.clone().unwrap_or_default(),
            fee: t.transfer_fee.map(format_plain).unwrap_or_default(), point: t.point_used.map(format_plain).unwrap_or_default(),
            business: t.scope == Some(TransactionScope::Business), ratio: format_plain(t.business_ratio.unwrap_or(100.0)),
            subject: t.accounting_subject.as_ref().and_then(|s| ACCOUNTING_SUBJECTS.iter().position(|x| x == s)).map(|i| i + 1).unwrap_or(0),
            counterparty: t.counterparty.clone().unwrap_or_default(),
            tax_cat: t.income_tax_category.and_then(|c| TAX_CATS.iter().position(|x| *x == c)).map(|i| i + 1).unwrap_or(0),
            withholding: t.withholding_tax.map(format_plain).unwrap_or_default(),
            advance: t.advance.as_ref().map(|a| a.for_whom.clone()).unwrap_or_default(),
            memo: t.memo.clone().unwrap_or_default(),
        }
    }
    fn draft_from_form(f: &Form) -> TxDraft {
        TxDraft {
            kind: f.index("kind"), date: f.text("date"), amount: f.text("amount"), title: f.text("title"),
            category: f.selected("category").unwrap_or_default(), account: f.selected("account").unwrap_or_default(), to: f.selected("to").unwrap_or_default(),
            fee: f.text("fee"), point: f.text("point"), business: f.checked("business"), ratio: f.text("ratio"), subject: f.index("subject"),
            counterparty: f.text("counterparty"), tax_cat: f.index("tax_cat"), withholding: f.text("withholding"), advance: f.text("advance"), memo: f.text("memo"),
        }
    }

    pub fn new_tx(&mut self) {
        let d = self.draft_default();
        let mut form = Form::new(FormKind::Tx { id: None }, "取引を追加", self.tx_fields(&d));
        form.submit_text = "追加".into();
        self.form = Some(form);
    }
    pub fn edit_tx(&mut self, id: &str) {
        let id = if id.is_empty() { self.sel_tx.clone().unwrap_or_default() } else { id.to_string() };
        let Some(t) = self.state.transactions.iter().find(|t| t.id == id).cloned() else { return };
        self.sel_tx = Some(id.clone());
        let d = self.draft_from_tx(&t);
        let mut form = Form::new(FormKind::Tx { id: Some(id) }, "取引を編集", self.tx_fields(&d));
        form.can_delete = true;
        self.form = Some(form);
    }
    pub fn duplicate_selected(&mut self) {
        let Some(t) = self.sel_tx.as_ref().and_then(|id| self.state.transactions.iter().find(|t| &t.id == id)).cloned() else { return };
        let mut copy = t;
        copy.date = today_string();
        copy.advance = None;
        copy.recurring_id = None;
        copy.monemy_source = None;
        let mut id = String::new();
        if self.mutate("取引を複製しました（日付は今日）", |s| { id = add_transaction(s, copy); Ok(()) }) {
            self.sel_tx = Some(id);
        }
    }
    pub fn delete_selected(&mut self) {
        let Some(id) = self.sel_tx.clone() else { return };
        self.delete_tx(&id);
    }
    fn delete_tx(&mut self, id: &str) {
        let group = self.state.transactions.iter().find(|t| t.id == id).and_then(|t| t.settlement_group_id.clone());
        let ok = self.mutate("取引を削除しました（Ctrl+Z で元に戻せます）", |s| {
            match &group { Some(g) => delete_settlement_group(s, g), None => { delete_transaction(s, id); } }
            Ok(())
        });
        if ok { self.sel_tx = None; }
    }

    fn submit_tx(&mut self, id: Option<String>) -> Res<()> {
        let f = self.form.as_ref().ok_or("")?.clone();
        let d = Self::draft_from_form(&f);
        let date = parse_date(&d.date).ok_or("日付を YYYY-MM-DD で入力してください。")?;
        let amount = parse_amount(&d.amount).filter(|a| *a > 0.0).ok_or("金額は 1 円以上の数値で入力してください。")?;
        if d.title.trim().is_empty() { return Err("内容を入力してください。".into()); }
        let kind = KINDS[d.kind.min(2)];
        let num = |s: &str, name: &str| -> Res<Option<f64>> {
            if s.trim().is_empty() { Ok(None) } else { parse_amount(s).filter(|v| *v >= 0.0).map(Some).ok_or(format!("{name}は 0 以上の数値で入力してください。")) }
        };
        let account = self.state.accounts.iter().find(|a| a.id == d.account).cloned().ok_or("口座を選んでください。")?;
        let mut tx = match &id { Some(id) => self.state.transactions.iter().find(|t| &t.id == id).cloned().ok_or("この取引はすでに削除されています。")?, None => Transaction::new(kind, amount, &date, "", &account.id, &d.title) };
        tx.kind = kind; tx.amount = amount; tx.date = date; tx.title = d.title.trim().to_string();
        tx.account_id = account.id.clone();
        tx.memo = opt(d.memo.trim().to_string());
        tx.ledger_id = account.ledger_id.clone();
        if kind == TransactionType::Transfer {
            if d.to == d.account { return Err("振替元と振替先は別の口座を選んでください。".into()); }
            tx.to_account_id = Some(d.to.clone());
            tx.transfer_fee = num(&d.fee, "手数料")?.filter(|v| *v > 0.0);
            tx.category_id = "transfer".into();
            tx.scope = None; tx.business_ratio = None; tx.accounting_subject = None; tx.counterparty = None; tx.income_tax_category = None; tx.withholding_tax = None; tx.point_used = None; tx.advance = None;
        } else {
            tx.to_account_id = None; tx.transfer_fee = None;
            tx.category_id = if self.category_choices(kind).iter().any(|c| c.0 == d.category) { d.category.clone() } else { return Err("カテゴリを選んでください。".into()) };
            tx.point_used = if kind == TransactionType::Expense { num(&d.point, "ポイント充当")?.filter(|v| *v > 0.0) } else { None };
            if tx.point_used.is_some_and(|p| p > amount) { return Err("ポイント充当は金額以下にしてください。".into()); }
            if d.business {
                let ratio = if d.ratio.is_empty() { 100.0 } else { parse_amount(&d.ratio).filter(|r| *r > 0.0 && *r <= 100.0).ok_or("事業割合は 1〜100 で入力してください。")? };
                tx.scope = Some(TransactionScope::Business);
                tx.business_ratio = Some(ratio);
                tx.accounting_subject = if d.subject == 0 { None } else { ACCOUNTING_SUBJECTS.get(d.subject - 1).map(|s| s.to_string()) };
                tx.counterparty = opt(d.counterparty.trim().to_string());
            } else {
                tx.scope = Some(TransactionScope::Personal);
                tx.business_ratio = None; tx.accounting_subject = None; tx.counterparty = None;
            }
            if kind == TransactionType::Income {
                tx.income_tax_category = if d.tax_cat == 0 { if d.business { Some(IncomeTaxCategory::Business) } else { None } } else { TAX_CATS.get(d.tax_cat - 1).copied() };
                tx.withholding_tax = num(&d.withholding, "源泉徴収税額")?.filter(|v| *v > 0.0);
                tx.advance = None;
            } else {
                tx.income_tax_category = None; tx.withholding_tax = None;
                let who = d.advance.trim();
                if who.is_empty() { tx.advance = None } else if tx.advance.as_ref().map(|a| a.for_whom.as_str()) != Some(who) {
                    tx.advance = Some(AdvanceInfo { for_whom: who.to_string(), reimbursed_at: tx.advance.as_ref().and_then(|a| a.reimbursed_at.clone()), reimbursement_tx_id: tx.advance.as_ref().and_then(|a| a.reimbursement_tx_id.clone()) });
                }
            }
        }
        let month = tx.date[..7].to_string();
        let mut new_id = String::new();
        let editing = id.is_some();
        self.mutate_form(if editing { "取引を更新しました" } else { "取引を追加しました" }, |s| {
            match &id {
                Some(id) => update_transaction(s, id, |t| *t = tx.clone()).map_err(e)?,
                None => new_id = add_transaction(s, tx.clone()),
            }
            Ok(())
        })?;
        if !editing { self.sel_tx = Some(new_id); }
        if month != self.month && self.search.is_empty() { self.month = month; }
        Ok(())
    }

    /// フォームからの変更。失敗はフォームにエラーとして出す。
    fn mutate_form(&mut self, done: &str, f: impl FnOnce(&mut FinanceState) -> Res<()>) -> Res<()> {
        if self.mutate(done, f) { Ok(()) } else { Err(std::mem::take(&mut self.notice)) }
    }

    // ---------- 口座 ----------
    fn account_form(&self, id: Option<&str>) -> Form {
        let a = id.and_then(|id| self.state.accounts.iter().find(|a| a.id == id));
        let ledgers = self.ledger_options();
        let cur_ledger = a.map(|a| account_ledger(a, &get_ledgers(&self.state)).id.clone()).or(self.ledger.clone());
        let mut fields = vec![
            Field::text("name", "口座名", a.map(|a| a.name.clone()).unwrap_or_default(), "例: 〇〇銀行"),
            Field::combo("type", "種類", ACCOUNT_KINDS.iter().map(|k| account_type_label(*k).to_string()).collect(), a.and_then(|a| ACCOUNT_KINDS.iter().position(|k| *k == a.kind)).unwrap_or(0)),
            Field::combo_ids("ledger", "元帳", ledgers, cur_ledger.as_deref()),
            Field::combo("usage", "用途", USAGES.iter().map(|u| usage_label(*u).to_string()).collect(), a.and_then(|a| a.usage_scope).and_then(|u| USAGES.iter().position(|x| *x == u)).unwrap_or(0)),
            Field::text("initial", "開始残高（円）", a.map(|a| format_plain(a.initial_balance)).unwrap_or_else(|| "0".into()), "カードは未払い額をマイナスで"),
            Field::text("closing", "締め日（カード）", a.and_then(|a| a.closing_day).map(format_plain).unwrap_or_default(), "1〜31。末日は 31"),
            Field::text("payday", "引落日（カード）", a.and_then(|a| a.payment_day).map(format_plain).unwrap_or_default(), "1〜31"),
            Field::combo("offset", "支払い月（カード）", strs(&["翌月払い", "翌々月払い"]), a.and_then(|a| a.payment_month_offset).map(|o| if o >= 2.0 { 1 } else { 0 }).unwrap_or(0)),
            Field::text("limit", "利用限度額（カード）", a.and_then(|a| a.credit_limit).map(format_plain).unwrap_or_default(), "任意"),
        ];
        let mut banks = vec![(String::new(), "指定なし".to_string())];
        banks.extend(self.state.accounts.iter().filter(|x| x.kind == AccountType::Bank && Some(x.id.as_str()) != id).map(|x| (x.id.clone(), x.name.clone())));
        fields.push(Field::combo_ids("bank", "引落口座（カード）", banks, a.and_then(|a| a.linked_bank_account_id.as_deref()).or(Some(""))));
        let mut form = Form::new(FormKind::Account { id: id.map(String::from) }, if a.is_some() { "口座を編集" } else { "口座を追加" }, fields);
        form.can_delete = a.is_some();
        if a.is_none() { form.submit_text = "追加".into(); }
        form
    }
    pub fn new_account(&mut self) {
        self.form = Some(self.account_form(None));
    }
    pub fn edit_account(&mut self, id: &str) {
        self.sel_account = Some(id.to_string());
        self.form = Some(self.account_form(Some(id)));
    }
    fn submit_account(&mut self, id: Option<String>) -> Res<()> {
        let f = self.form.as_ref().ok_or("")?.clone();
        let name = f.text("name");
        if name.is_empty() { return Err("口座名を入力してください。".into()); }
        let initial = if f.text("initial").is_empty() { 0.0 } else { parse_amount(&f.text("initial")).ok_or("開始残高は数値で入力してください。")? };
        let kind = ACCOUNT_KINDS[f.index("type").min(7)];
        let day = |k: &str, label: &str| -> Res<Option<f64>> {
            let t = f.text(k);
            if t.is_empty() { return Ok(None); }
            parse_amount(&t).filter(|d| (1.0..=31.0).contains(d) && d.fract() == 0.0).map(Some).ok_or(format!("{label}は 1〜31 で入力してください。"))
        };
        let (closing, payday) = (day("closing", "締め日")?, day("payday", "引落日")?);
        let limit = if f.text("limit").is_empty() { None } else { Some(parse_amount(&f.text("limit")).filter(|v| *v >= 0.0).ok_or("利用限度額は 0 以上で入力してください。")?) };
        let ledger = f.selected("ledger");
        let usage = USAGES[f.index("usage").min(2)];
        let offset = if f.index("offset") == 1 { 2.0 } else { 1.0 };
        let bank = f.selected("bank").and_then(opt);
        let is_card = kind == AccountType::Credit;
        let apply = move |a: &mut Account| {
            a.name = name.clone(); a.kind = kind; a.initial_balance = initial; a.usage_scope = Some(usage); a.ledger_id = ledger.clone();
            a.closing_day = if is_card { closing } else { None };
            a.payment_day = if is_card { payday } else { None };
            a.payment_month_offset = if is_card { Some(offset) } else { None };
            a.credit_limit = if is_card { limit } else { None };
            a.linked_bank_account_id = if is_card { bank.clone() } else { None };
        };
        match id {
            Some(id) => self.mutate_form("口座を更新しました", |s| { update_account(s, &id, apply); Ok(()) }),
            None => {
                let mut a = Account { id: String::new(), name: String::new(), kind, usage_scope: None, ledger_id: None, initial_balance: 0.0, currency: None, fx_rate_to_jpy: None, institution: None, note: None, closing_day: None, payment_day: None, payment_month_offset: None, payment_warning_days: None, confirmed_billings: None, credit_limit: None, linked_bank_account_id: None, extra: Default::default() };
                apply(&mut a);
                self.mutate_form("口座を追加しました", |s| { add_account(s, a); Ok(()) })
            }
        }
    }
    fn delete_account(&mut self, id: &str) -> Res<()> {
        if self.state.transactions.iter().any(|t| t.account_id == id || t.to_account_id.as_deref() == Some(id)) {
            return Err("取引がある口座は削除できません。先に取引を移すか削除してください。".into());
        }
        if self.state.accounts.len() <= 1 { return Err("最後の口座は削除できません。".into()); }
        self.mutate_form("口座を削除しました", |s| { delete_account(s, id); Ok(()) })?;
        self.sel_account = None;
        Ok(())
    }

    // ---------- 計画 ----------
    pub fn new_budget(&mut self) {
        self.form = Some(self.budget_form(None));
    }
    fn budget_form(&self, cat: Option<&str>) -> Form {
        let cur = cat.and_then(|c| self.state.budgets.iter().find(|b| b.category_id == c && b.ledger_id == self.ledger));
        let mut form = Form::new(FormKind::Budget { category: cat.map(String::from) }, "予算を設定", vec![
            Field::combo_ids("category", "カテゴリ", self.category_choices(TransactionType::Expense), cat),
            Field::text("limit", "月の上限（円）", cur.map(|b| format_plain(b.monthly_limit)).unwrap_or_default(), "例: 30,000"),
            Field::note(format!("対象の元帳: {}", self.ledger.as_ref().and_then(|id| get_ledgers(&self.state).into_iter().find(|l| &l.id == id)).map(|l| l.name).unwrap_or_else(|| "すべて".into()))),
        ]);
        form.can_delete = cur.is_some();
        form
    }
    fn submit_budget(&mut self) -> Res<()> {
        let f = self.form.as_ref().ok_or("")?.clone();
        let category = f.selected("category").ok_or("カテゴリを選んでください。")?;
        let limit = parse_amount(&f.text("limit")).filter(|v| *v > 0.0).ok_or("上限は 1 円以上で入力してください。")?;
        let ledger = self.ledger.clone();
        self.mutate_form("予算を保存しました", |s| { upsert_budget(s, Budget { category_id: category, monthly_limit: limit, ledger_id: ledger }); Ok(()) })
    }
    fn goal_form(&self, id: Option<&str>) -> Form {
        let g = id.and_then(|id| self.state.savings_goals.iter().find(|g| g.id == id));
        let mut form = Form::new(FormKind::Goal { id: id.map(String::from) }, if g.is_some() { "貯蓄目標を編集" } else { "貯蓄目標を追加" }, vec![
            Field::text("title", "目標名", g.map(|g| g.title.clone()).unwrap_or_default(), "例: 旅行資金"),
            Field::text("target", "目標額（円）", g.map(|g| format_plain(g.target_amount)).unwrap_or_default(), ""),
            Field::text("current", "現在の積立額（円）", g.map(|g| format_plain(g.current_amount)).unwrap_or_else(|| "0".into()), ""),
            Field::text("date", "期限", g.and_then(|g| g.target_date.clone()).unwrap_or_default(), "2027-03-31（任意）"),
            Field::text("monthly", "毎月の積立（円）", g.and_then(|g| g.monthly_contribution).map(format_plain).unwrap_or_default(), "任意"),
        ]);
        form.can_delete = g.is_some();
        form
    }
    fn submit_goal(&mut self, id: Option<String>) -> Res<()> {
        let f = self.form.as_ref().ok_or("")?.clone();
        let title = f.text("title");
        if title.is_empty() { return Err("目標名を入力してください。".into()); }
        let target = parse_amount(&f.text("target")).filter(|v| *v > 0.0).ok_or("目標額は 1 円以上で入力してください。")?;
        let current = if f.text("current").is_empty() { 0.0 } else { parse_amount(&f.text("current")).filter(|v| *v >= 0.0).ok_or("現在額は 0 以上で入力してください。")? };
        let date = if f.text("date").is_empty() { None } else { Some(parse_date(&f.text("date")).ok_or("期限を YYYY-MM-DD で入力してください。")?) };
        let monthly = if f.text("monthly").is_empty() { None } else { Some(parse_amount(&f.text("monthly")).filter(|v| *v >= 0.0).ok_or("毎月の積立は 0 以上で入力してください。")?) };
        let ledger = self.ledger.clone();
        self.mutate_form("貯蓄目標を保存しました", |s| {
            match &id {
                Some(id) => if let Some(g) = s.savings_goals.iter_mut().find(|g| &g.id == id) { g.title = title; g.target_amount = target; g.current_amount = current; g.target_date = date; g.monthly_contribution = monthly; },
                None => add_savings_goal(s, SavingsGoal { id: String::new(), title, target_amount: target, current_amount: current, target_date: date, monthly_contribution: monthly, ledger_id: ledger, note: None }),
            }
            Ok(())
        })
    }
    fn purchase_form(&self, id: Option<&str>) -> Form {
        let p = id.and_then(|id| self.state.purchase_candidates.iter().flatten().find(|p| p.id == id));
        let done = p.is_some_and(|p| status_of(p) == PurchaseStatus::Purchased);
        let mut fields = vec![
            Field::text("title", "品名", p.map(|p| p.title.clone()).unwrap_or_default(), "例: ノートPC"),
            Field::combo_ids("category", "カテゴリ", self.category_choices(TransactionType::Expense), p.map(|p| p.category_id.as_str())),
            Field::text("amount", "金額（円）", p.map(|p| format_plain(p.amount)).unwrap_or_default(), ""),
            Field::text("month", "購入予定月", p.map(|p| p.month.clone()).unwrap_or_else(|| self.month.clone()), "2026-12"),
            Field::combo("priority", "優先度", strs(&["指定なし", "今すぐ", "そのうち", "いつか"]), p.and_then(|p| p.priority).map(|n| n as usize).unwrap_or(0)),
            Field::text("note", "メモ", p.and_then(|p| p.note.clone()).unwrap_or_default(), "任意"),
        ];
        if !done {
            fields.push(Field::check("record", "購入済みにして支出を記録する", false));
            fields.push(Field::combo_ids("account", "支払い口座（記録する場合）", self.all_accounts(), p.and_then(|p| p.account_id.as_deref())));
            fields.push(Field::text("date", "購入日（記録する場合）", today_string(), ""));
        }
        let mut form = Form::new(FormKind::Purchase { id: id.map(String::from) }, if p.is_some() { "購入計画を編集" } else { "購入候補を追加" }, fields);
        form.can_delete = p.is_some();
        form
    }
    fn submit_purchase(&mut self, id: Option<String>) -> Res<()> {
        let f = self.form.as_ref().ok_or("")?.clone();
        let title = f.text("title");
        if title.is_empty() { return Err("品名を入力してください。".into()); }
        let amount = parse_amount(&f.text("amount")).filter(|v| *v > 0.0 && v.fract() == 0.0).ok_or("金額は 1 円以上の整数で入力してください。")?;
        let month = f.text("month");
        if month.len() != 7 || parse_date(&format!("{month}-01")).is_none() { return Err("購入予定月を YYYY-MM で入力してください。".into()); }
        let category = f.selected("category").ok_or("カテゴリを選んでください。")?;
        let priority = match f.index("priority") { 0 => None, n => Some(n as u8) };
        let note = opt(f.text("note"));
        let record = f.checked("record");
        let account = f.selected("account");
        let date = f.field("date").map(|_| f.text("date"));
        let ledger = self.ledger.clone();
        let existing = id.clone();
        self.mutate_form(if record { "購入を記録しました" } else { "購入計画を保存しました" }, |s| {
            let mut c = existing.as_ref().and_then(|id| s.purchase_candidates.iter().flatten().find(|p| &p.id == id).cloned()).unwrap_or(PurchaseCandidate {
                id: String::new(), title: String::new(), category_id: String::new(), amount: 0.0, foreign_price: None, month: String::new(), ledger_id: ledger, priority: None, note: None, url: None, installment: None, status: None, planned_date: None, account_id: None, purchased_at: None,
            });
            c.title = title; c.category_id = category; c.amount = amount as f64; c.month = month; c.priority = priority; c.note = note;
            let cid = if c.id.is_empty() { new_id("purchase") } else { c.id.clone() };
            c.id = cid.clone();
            save_purchase_candidate(s, c, existing.as_deref());
            if record {
                let d = parse_date(date.as_deref().unwrap_or("")).ok_or("購入日を YYYY-MM-DD で入力してください。")?;
                record_purchase(s, &cid, account.as_deref().unwrap_or(""), &d).map_err(e)?;
            }
            Ok(())
        })
    }
    fn recurring_form(&self, id: Option<&str>) -> Form {
        let r = id.and_then(|id| self.state.recurring_items.iter().find(|r| r.id == id));
        let kind = r.map(|r| r.kind).unwrap_or(TransactionType::Expense);
        let mut form = Form::new(FormKind::Recurring { id: id.map(String::from) }, if r.is_some() { "定期項目を編集" } else { "定期項目を追加" }, vec![
            Field::text("title", "名前", r.map(|r| r.title.clone()).unwrap_or_default(), "例: 家賃"),
            Field::combo("kind", "種類", strs(&["支出", "収入"]), if kind == TransactionType::Income { 1 } else { 0 }),
            Field::text("amount", "金額（円）", r.map(|r| format_plain(r.amount)).unwrap_or_default(), ""),
            Field::text("day", "毎月の日", r.map(|r| format_plain(r.day_of_month)).unwrap_or_else(|| "1".into()), "1〜31"),
            Field::combo_ids("account", "口座", self.scoped_accounts(), r.map(|r| r.account_id.as_str())),
            Field::combo_ids("category", "カテゴリ（支出）", self.category_choices(TransactionType::Expense), r.map(|r| r.category_id.as_str())),
            Field::combo_ids("income_category", "カテゴリ（収入）", self.category_choices(TransactionType::Income), r.map(|r| r.category_id.as_str())),
            Field::check("active", "有効", r.map(|r| r.is_active).unwrap_or(true)),
            Field::check("record", "今月分を取引として記録する", false),
        ]);
        form.can_delete = r.is_some();
        form
    }
    fn submit_recurring(&mut self, id: Option<String>) -> Res<()> {
        let f = self.form.as_ref().ok_or("")?.clone();
        let title = f.text("title");
        if title.is_empty() { return Err("名前を入力してください。".into()); }
        let amount = parse_amount(&f.text("amount")).filter(|v| *v > 0.0).ok_or("金額は 1 円以上で入力してください。")?;
        let day = parse_amount(&f.text("day")).filter(|d| (1.0..=31.0).contains(d) && d.fract() == 0.0).ok_or("日は 1〜31 で入力してください。")?;
        let kind = if f.index("kind") == 1 { TransactionType::Income } else { TransactionType::Expense };
        let category = f.selected(if kind == TransactionType::Income { "income_category" } else { "category" }).ok_or("カテゴリを選んでください。")?;
        let account = f.selected("account").ok_or("口座を選んでください。")?;
        let (active, record, month) = (f.checked("active"), f.checked("record"), self.month.clone());
        let existing = id.clone();
        self.mutate_form("定期項目を保存しました", |s| {
            let rid = existing.clone().unwrap_or_else(|| new_id("rec"));
            let item = RecurringItem { id: rid.clone(), title, kind, amount, category_id: category, account_id: account, day_of_month: day, is_active: active, scope: None, accounting_subject: None };
            match s.recurring_items.iter_mut().find(|r| r.id == rid) {
                Some(r) => { let (scope, subject) = (r.scope, r.accounting_subject.clone()); *r = item; r.scope = scope; r.accounting_subject = subject; }
                None => add_recurring_item(s, item),
            }
            if record { record_recurring_for_month(s, &rid, &month).map_err(e)?; }
            Ok(())
        })
    }
    fn reimburse_form(&self, id: &str) -> Form {
        let t = self.state.transactions.iter().find(|t| t.id == id);
        let mut form = Form::new(FormKind::Reimburse { id: id.into() }, "立替を回収", vec![
            Field::note(t.map(|t| format!("{}（{}）{} を回収します。", t.title, t.advance.as_ref().map(|a| a.for_whom.as_str()).unwrap_or(""), format_jpy(t.amount))).unwrap_or_default()),
            Field::combo_ids("account", "入金先", self.all_accounts(), t.map(|t| t.account_id.as_str())),
            Field::text("date", "回収日", today_string(), ""),
        ]);
        form.submit_text = "回収済みにする".into();
        form
    }
    fn submit_reimburse(&mut self, id: String) -> Res<()> {
        let f = self.form.as_ref().ok_or("")?.clone();
        let date = parse_date(&f.text("date")).ok_or("回収日を YYYY-MM-DD で入力してください。")?;
        let account = f.selected("account").ok_or("入金先を選んでください。")?;
        self.mutate_form("立替を回収済みにしました", |s| reimburse_advance(s, &id, &account, &date).map_err(e))
    }
    pub fn plan_action(&mut self, kind: &str, id: &str) {
        self.form = Some(match kind {
            "budget" => self.budget_form(Some(id)),
            "goal" => self.goal_form(Some(id)),
            "purchase" => self.purchase_form(Some(id)),
            "recurring" => self.recurring_form(Some(id)),
            "advance" => self.reimburse_form(id),
            _ => return,
        });
    }
    pub fn new_goal(&mut self) { self.form = Some(self.goal_form(None)); }
    pub fn new_purchase(&mut self) { self.form = Some(self.purchase_form(None)); }
    pub fn new_recurring(&mut self) { self.form = Some(self.recurring_form(None)); }

    // ---------- 元帳・カテゴリ ----------
    pub fn ledger_form(&mut self, id: Option<&str>) {
        let l = id.and_then(|id| get_ledgers(&self.state).into_iter().find(|l| l.id == id));
        let mut form = Form::new(FormKind::Ledger { id: id.map(String::from) }, if l.is_some() { "元帳を編集" } else { "元帳を追加" }, vec![
            Field::text("name", "名前", l.as_ref().map(|l| l.name.clone()).unwrap_or_default(), "例: 副業"),
            Field::combo("kind", "種類", USAGES.iter().map(|u| usage_label(*u).to_string()).collect(), l.as_ref().and_then(|l| USAGES.iter().position(|u| *u == l.kind)).unwrap_or(2)),
        ]);
        form.can_delete = l.is_some() && get_ledgers(&self.state).len() > 1;
        form.delete_text = "削除（取引は別の元帳へ移動）".into();
        self.form = Some(form);
    }
    fn submit_ledger(&mut self, id: Option<String>) -> Res<()> {
        let f = self.form.as_ref().ok_or("")?.clone();
        let name = f.text("name");
        if name.is_empty() { return Err("名前を入力してください。".into()); }
        let kind = USAGES[f.index("kind").min(2)];
        self.mutate_form("元帳を保存しました", |s| {
            match &id { Some(id) => update_ledger(s, id, Some(&name), None), None => { add_ledger(s, &name, kind, None, None); } }
            Ok(())
        })
    }
    pub fn new_category(&mut self) {
        let mut form = Form::new(FormKind::Category, "独自カテゴリを追加", vec![
            Field::text("name", "名前", "", "例: サブスク"),
            Field::combo("kind", "種類", strs(&["支出", "収入"]), 0),
            Field::text("color", "色（#RRGGBB）", "#0F766E", ""),
            Field::combo("subject", "既定の勘定科目（支出）", { let mut v = vec!["なし".to_string()]; v.extend(ACCOUNTING_SUBJECTS.iter().map(|s| s.to_string())); v }, 0),
        ]);
        form.submit_text = "追加".into();
        self.form = Some(form);
    }
    fn submit_category(&mut self) -> Res<()> {
        let f = self.form.as_ref().ok_or("")?.clone();
        let name = f.text("name");
        if name.is_empty() { return Err("名前を入力してください。".into()); }
        let color = f.text("color");
        if color.len() != 7 || !color.starts_with('#') || !color[1..].chars().all(|c| c.is_ascii_hexdigit()) { return Err("色は #RRGGBB の形式で入力してください。".into()); }
        let kind = if f.index("kind") == 1 { CategoryKind::Income } else { CategoryKind::Expense };
        let subject = if kind == CategoryKind::Expense && f.index("subject") > 0 { ACCOUNTING_SUBJECTS.get(f.index("subject") - 1).map(|s| s.to_string()) } else { None };
        self.mutate_form("カテゴリを追加しました", |s| {
            save_custom_category(s, CategoryDef { id: new_id("custom"), name, kind, color, icon: None, memo: None, default_accounting_subject: subject }, None);
            Ok(())
        })
    }

    // ---------- 税務 ----------
    pub fn tax_form(&mut self) {
        let p = self.settings.tax_for(self.tax_year, self.ledger.as_deref());
        let mut form = Form::new(FormKind::TaxParams, &format!("{}年分の税の前提（{}）", self.tax_year, self.ledger_name()), vec![
            Field::combo("blue", "青色申告特別控除", strs(&["なし（白色）", "10万円", "55万円", "65万円（e-Tax・電子帳簿）"]), p.blue.min(3)),
            Field::text("social", "社会保険料控除（円）", format_plain(p.social_insurance), "国民年金・国保・小規模企業共済など"),
            Field::text("other", "その他の所得控除（円）", format_plain(p.other_deductions), "配偶者控除・医療費控除・生命保険料控除など"),
            Field::text("basic", "基礎控除（手入力・空欄で自動）", p.basic_override.map(format_plain).unwrap_or_default(), "合計所得に応じて自動計算します"),
            Field::combo("method", "消費税の課税方式", strs(&["免税事業者", "本則課税", "簡易課税", "2割特例（インボイス登録）"]), p.method.min(3)),
            Field::combo("stype", "簡易課税の事業区分", strs(&["第1種 卸売 90%", "第2種 小売 80%", "第3種 製造等 70%", "第4種 その他 60%", "第5種 サービス等 50%", "第6種 不動産 40%"]), p.simplified_type.min(5)),
            Field::note("概算用の前提です。実際の申告内容とは異なる場合があります。"),
        ]);
        form.can_delete = false;
        self.form = Some(form);
    }
    fn submit_tax(&mut self) -> Res<()> {
        let f = self.form.as_ref().ok_or("")?.clone();
        let money = |k: &str, label: &str| -> Res<f64> { if f.text(k).is_empty() { Ok(0.0) } else { parse_amount(&f.text(k)).filter(|v| *v >= 0.0).ok_or(format!("{label}は 0 以上の数値で入力してください。")) } };
        let p = TaxParams {
            blue: f.index("blue"), social_insurance: money("social", "社会保険料控除")?, other_deductions: money("other", "その他の所得控除")?,
            basic_override: if f.text("basic").is_empty() { None } else { Some(money("basic", "基礎控除")?) },
            method: f.index("method"), simplified_type: f.index("stype"),
        };
        self.settings.tax.insert(Settings::tax_key(self.tax_year, self.ledger.as_deref()), p);
        self.settings.save(&self.dir);
        self.notice = "税の前提を保存しました".into();
        Ok(())
    }
    pub fn ledger_name(&self) -> String {
        self.ledger.as_ref().and_then(|id| get_ledgers(&self.state).into_iter().find(|l| &l.id == id)).map(|l| l.name).unwrap_or_else(|| "すべての元帳".into())
    }
    pub fn tax_year_shift(&mut self, d: i32) {
        self.tax_year += d;
    }

    // ---------- ファイル ----------
    fn save_text(&mut self, name: &str, filter: &str, ext: &str, text: String, done: &str) {
        match self.platform.save_file(name, filter, ext, text.as_bytes()) {
            Ok(Some(p)) => self.notice = format!("{done}: {}", p.display()),
            Ok(None) => {}
            Err(m) => self.notice = m,
        }
    }
    pub fn export_csv(&mut self) {
        let scoped = self.scoped();
        let txs: Vec<Transaction> = if self.search.trim().is_empty() { month_transactions_vec(&scoped.transactions, &self.month) } else { scoped.transactions.clone() };
        let csv = build_transactions_csv(&txs, &account_names(&self.state), self.state.custom_categories.as_deref());
        self.save_text(&format!("取引_{}.csv", self.month), "CSV", "csv", csv, "取引を書き出しました");
    }
    pub fn export_tax_csv(&mut self) {
        let scoped = self.scoped();
        let txs = self.tax_scope_txs(&scoped);
        let csv = build_transactions_csv(&txs, &account_names(&self.state), self.state.custom_categories.as_deref());
        self.save_text(&format!("取引_{}年.csv", self.tax_year), "CSV", "csv", csv, "取引を書き出しました");
    }
    pub fn export_journal(&mut self) {
        let scoped = self.scoped();
        let txs = self.tax_scope_txs(&scoped);
        let csv = journal_csv(&journal_entries(&self.state, &txs));
        self.save_text(&format!("仕訳_{}年.csv", self.tax_year), "CSV", "csv", csv, "仕訳を書き出しました");
    }
    pub fn export_backup(&mut self) {
        match serialize_backup(&self.state, &chrono::Utc::now().to_rfc3339()) {
            Ok(json) => self.save_text(&format!("dmm-backup-{}.json", today_string()), "バックアップ", "json", json, "バックアップを保存しました"),
            Err(err) => self.notice = err.to_string(),
        }
    }
    pub fn import_backup(&mut self) {
        match self.platform.open_text("バックアップ", &["json"]) {
            Ok(Some((_, text))) => match parse_backup(&text) {
                Ok(state) => {
                    let mut form = Form::new(FormKind::RestoreConfirm, "バックアップから復元", vec![Field::note(format!("取引 {} 件・口座 {} をこのバックアップの内容に置き換えます。現在のデータは backups フォルダに自動保存され、「元に戻す」でも戻せます。", state.transactions.len(), state.accounts.len()))]);
                    form.submit_text = "復元する".into();
                    self.pending_restore = Some(state);
                    self.form = Some(form);
                }
                Err(err) => self.notice = format!("復元できませんでした: {err}"),
            },
            Ok(None) => {}
            Err(m) => self.notice = m,
        }
    }
    pub fn import_monemy(&mut self) {
        match self.platform.open_text("Monemy CSV", &["csv"]) {
            Ok(Some((_, text))) => match parse_monemy_csv(&text) {
                Ok(rows) => {
                    let accts: Vec<(String, String)> = self.state.accounts.iter().filter(|a| a.kind != AccountType::Debit && a.currency.map_or(true, |c| c == CurrencyCode::Jpy)).map(|a| (a.id.clone(), a.name.clone())).collect();
                    if accts.is_empty() { self.notice = "取り込める口座がありません。".into(); return; }
                    self.pending_rows = rows;
                    let mut form = Form::new(FormKind::MonemyAccount, "Monemy CSV の取り込み", vec![Field::note(format!("{} 件の取引を読み取りました。取り込み先の口座を選んでください。", self.pending_rows.len())), Field::combo_ids("account", "取り込み先", accts, None)]);
                    form.submit_text = "内容を確認".into();
                    self.form = Some(form);
                }
                Err(err) => self.notice = format!("取り込めませんでした: {err}"),
            },
            Ok(None) => {}
            Err(m) => self.notice = m,
        }
    }
    pub fn open_data_folder(&mut self) {
        self.platform.open_folder(&self.dir);
    }
    pub fn load_sample(&mut self) {
        let mut f = Form::new(FormKind::SampleConfirm, "サンプルデータで置き換え", vec![Field::note("現在のデータをサンプルデータに置き換えます。「元に戻す」で戻せます。")]);
        f.submit_text = "置き換える".into();
        self.form = Some(f);
    }
    pub fn clear_all(&mut self) {
        let mut f = Form::new(FormKind::ClearConfirm, "すべて消去", vec![Field::note("すべての取引・口座・予算を消去して初期状態に戻します。現在のデータは backups フォルダに自動保存され、「元に戻す」でも戻せます。")]);
        f.submit_text = "消去する".into();
        self.form = Some(f);
    }
    fn auto_backup(&self) {
        if let Ok(json) = serialize_backup(&self.state, &chrono::Utc::now().to_rfc3339()) {
            let dir = self.dir.join("backups");
            let _ = std::fs::create_dir_all(&dir);
            let _ = std::fs::write(dir.join(format!("auto-{}.json", chrono::Local::now().format("%Y%m%d-%H%M%S%3f"))), json);
        }
    }
    fn replace_all(&mut self, next: FinanceState, done: &str) -> Res<()> {
        self.auto_backup();
        self.mutate_form(done, |s| { *s = next; Ok(()) })?;
        if let Some(store) = self.store.as_mut() { let _ = store.replace(&self.state); }
        self.ledger = None;
        self.sel_tx = None;
        self.sel_account = None;
        Ok(())
    }

    // ---------- フォーム操作 ----------
    pub fn form_edit(&mut self, i: usize, text: &str) {
        if let Some(f) = self.form.as_mut().and_then(|f| f.fields.get_mut(i)) { f.text = text.to_string(); }
    }
    pub fn form_check(&mut self, i: usize, v: bool) {
        let rebuild = self.form.as_ref().is_some_and(|f| matches!(f.kind, FormKind::Tx { .. }) && f.fields.get(i).is_some_and(|x| x.key == "business"));
        if let Some(f) = self.form.as_mut().and_then(|f| f.fields.get_mut(i)) { f.checked = v; }
        if rebuild { self.rebuild_tx_form(); }
    }
    pub fn form_combo(&mut self, i: usize, idx: usize) {
        let mut rebuild = false;
        if let Some(form) = self.form.as_mut() {
            if let Some(f) = form.fields.get_mut(i) {
                f.index = idx;
                rebuild = matches!(form.kind, FormKind::Tx { .. }) && matches!(f.key, "kind" | "tax_cat");
            }
        }
        if rebuild { self.rebuild_tx_form(); }
    }
    fn rebuild_tx_form(&mut self) {
        let Some(form) = self.form.clone() else { return };
        let mut d = Self::draft_from_form(&form);
        let kind = KINDS[d.kind.min(2)];
        if kind != TransactionType::Transfer && !self.category_choices(kind).iter().any(|c| c.0 == d.category) {
            d.category = self.category_choices(kind).first().map(|c| c.0.clone()).unwrap_or_default();
        }
        let fields = self.tx_fields(&d); if let Some(f) = self.form.as_mut() { f.fields = fields; }
    }
    pub fn form_cancel(&mut self) {
        self.form = None;
        self.pending_rows.clear();
        self.pending_plan = None;
        self.pending_restore = None;
    }
    pub fn form_delete(&mut self) {
        let Some(kind) = self.form.as_ref().map(|f| f.kind.clone()) else { return };
        let r: Res<()> = match kind {
            FormKind::Tx { id: Some(id) } => { self.delete_tx(&id); Ok(()) }
            FormKind::Account { id: Some(id) } => self.delete_account(&id),
            FormKind::Budget { .. } => {
                let cat = self.form.as_ref().and_then(|f| f.selected("category")).unwrap_or_default();
                let ledger = self.ledger.clone();
                self.mutate_form("予算を削除しました", |s| { remove_budget(s, &cat, ledger.as_deref()); Ok(()) })
            }
            FormKind::Goal { id: Some(id) } => self.mutate_form("貯蓄目標を削除しました", |s| { delete_savings_goal(s, &id); Ok(()) }),
            FormKind::Purchase { id: Some(id) } => self.mutate_form("購入計画を削除しました", |s| { remove_purchase_candidate(s, &id); Ok(()) }),
            FormKind::Recurring { id: Some(id) } => self.mutate_form("定期項目を削除しました", |s| { delete_recurring_item(s, &id); Ok(()) }),
            FormKind::Ledger { id: Some(id) } => {
                let dest = get_ledgers(&self.state).into_iter().find(|l| l.id != id).map(|l| l.id);
                match dest {
                    Some(d) => { let r = self.mutate_form("元帳を削除しました", |s| { delete_ledger(s, &id, &d); Ok(()) }); if r.is_ok() && self.ledger.as_deref() == Some(id.as_str()) { self.ledger = None; } r }
                    None => Err("最後の元帳は削除できません。".into()),
                }
            }
            _ => Ok(()),
        };
        self.finish_form(r);
    }
    pub fn form_submit(&mut self) {
        let Some(kind) = self.form.as_ref().map(|f| f.kind.clone()) else { return };
        let r = match kind {
            FormKind::Tx { id } => self.submit_tx(id),
            FormKind::Account { id } => self.submit_account(id),
            FormKind::Budget { .. } => self.submit_budget(),
            FormKind::Goal { id } => self.submit_goal(id),
            FormKind::Purchase { id } => self.submit_purchase(id),
            FormKind::Recurring { id } => self.submit_recurring(id),
            FormKind::Reimburse { id } => self.submit_reimburse(id),
            FormKind::Ledger { id } => self.submit_ledger(id),
            FormKind::Category => self.submit_category(),
            FormKind::TaxParams => self.submit_tax(),
            FormKind::MonemyAccount => {
                let acct = self.form.as_ref().and_then(|f| f.selected("account")).unwrap_or_default();
                match plan_monemy_import(&self.state, &self.pending_rows, &acct) {
                    Ok(plan) => {
                        let msg = format!("追加 {} 件（収入 {}・支出 {}）／重複のためスキップ {} 件／期間 {} 〜 {}", plan.added, format_jpy(plan.income), format_jpy(plan.expense), plan.duplicates, plan.start_date.clone().unwrap_or_default(), plan.end_date.clone().unwrap_or_default());
                        let mut f = Form::new(FormKind::MonemyConfirm, "取り込み内容の確認", vec![Field::note(msg)]);
                        f.submit_text = if plan.added == 0 { "閉じる".into() } else { "取り込む".into() };
                        self.pending_plan = Some(plan);
                        self.form = Some(f);
                        return;
                    }
                    Err(err) => Err(err.to_string()),
                }
            }
            FormKind::MonemyConfirm => match self.pending_plan.take() {
                Some(plan) if plan.added > 0 => { let n = plan.added; self.mutate_form(&format!("{n} 件の取引を取り込みました"), |s| { apply_monemy_plan(s, plan); Ok(()) }) }
                _ => Ok(()),
            },
            FormKind::RestoreConfirm => match self.pending_restore.take() { Some(s) => self.replace_all(s, "バックアップから復元しました"), None => Ok(()) },
            FormKind::ClearConfirm => self.replace_all(empty_state(), "すべて消去しました"),
            FormKind::SampleConfirm => self.replace_all(dmm_core::sample::sample_current(), "サンプルデータに置き換えました"),
        };
        self.finish_form(r);
    }
    fn finish_form(&mut self, r: Res<()>) {
        match r {
            Ok(()) => self.form_cancel(),
            Err(m) => { if let Some(f) = self.form.as_mut() { f.error = m; } }
        }
    }
}

#[derive(Default, Clone)]
struct TxDraft {
    kind: usize, date: String, amount: String, title: String, category: String, account: String, to: String, fee: String, point: String,
    business: bool, ratio: String, subject: usize, counterparty: String, tax_cat: usize, withholding: String, advance: String, memo: String,
}

fn format_plain(v: f64) -> String {
    if v.fract() == 0.0 { format!("{}", v as i64) } else { format!("{v}") }
}

fn month_transactions_vec(txs: &[Transaction], month: &str) -> Vec<Transaction> {
    dmm_core::metrics::month_transactions(txs, month).cloned().collect()
}

pub fn wire(ctl: &Rc<RefCell<Ctl>>, ui: &App) {
    let d = ui.global::<Data>();
    macro_rules! hook {
        ($setter:ident, |$c:ident $(, $a:ident)*| $body:block) => {{
            let ctl = ctl.clone();
            d.$setter(move |$($a),*| { let mut $c = ctl.borrow_mut(); $body; $c.refresh(); });
        }};
    }
    hook!(on_navigate, |c, v| { c.navigate(v) });
    hook!(on_month_prev, |c| { c.shift(-1) });
    hook!(on_month_next, |c| { c.shift(1) });
    hook!(on_month_today, |c| { c.month = current_month_key() });
    hook!(on_ledger_changed, |c, i| { c.set_ledger(i.max(0) as usize) });
    hook!(on_undo, |c| { c.do_undo() });
    hook!(on_redo, |c| { c.do_redo() });
    hook!(on_theme_changed, |c, dark| { c.set_dark(dark) });
    hook!(on_dismiss_notice, |c| { c.notice.clear() });
    {
        let ctl = ctl.clone();
        d.on_scale_changed(move |i| {
            let mut c = ctl.borrow_mut();
            c.settings.ui_scale = i.max(0) as usize;
            c.settings.save(&c.dir);
            c.apply_scale();
            c.refresh();
        });
    }
    hook!(on_dash_action, |c, id| { c.dash_action(&id) });
    hook!(on_search_changed, |c, t| { c.search = t.to_string(); c.sel_tx = None });
    hook!(on_select_tx, |c, id| { c.sel_tx = if id.is_empty() { None } else { Some(id.to_string()) } });
    hook!(on_edit_tx, |c, id| { c.edit_tx(&id) });
    hook!(on_new_tx, |c| { c.new_tx() });
    hook!(on_delete_selected, |c| { c.delete_selected() });
    hook!(on_duplicate_selected, |c| { c.duplicate_selected() });
    hook!(on_export_csv, |c| { c.export_csv() });
    hook!(on_select_account, |c, id| { c.sel_account = Some(id.to_string()) });
    hook!(on_new_account, |c| { c.new_account() });
    hook!(on_edit_account, |c, id| { c.edit_account(&id) });
    hook!(on_plan_action, |c, k, id| { c.plan_action(&k, &id) });
    hook!(on_new_budget, |c| { c.new_budget() });
    hook!(on_new_goal, |c| { c.new_goal() });
    hook!(on_new_purchase, |c| { c.new_purchase() });
    hook!(on_new_recurring, |c| { c.new_recurring() });
    hook!(on_tax_year_prev, |c| { c.tax_year_shift(-1) });
    hook!(on_tax_year_next, |c| { c.tax_year_shift(1) });
    hook!(on_tax_edit_params, |c| { c.tax_form() });
    hook!(on_tax_export_csv, |c| { c.export_tax_csv() });
    hook!(on_tax_export_journal, |c| { c.export_journal() });
    hook!(on_export_backup, |c| { c.export_backup() });
    hook!(on_import_backup, |c| { c.import_backup() });
    hook!(on_import_monemy, |c| { c.import_monemy() });
    hook!(on_new_ledger, |c| { c.ledger_form(None) });
    hook!(on_ledger_action, |c, _k, id| { c.ledger_form(Some(&id)) });
    hook!(on_new_category, |c| { c.new_category() });
    hook!(on_load_sample, |c| { c.load_sample() });
    hook!(on_clear_all, |c| { c.clear_all() });
    hook!(on_open_data_folder, |c| { c.open_data_folder() });
    hook!(on_form_edit, |c, i, t| { c.form_edit(i as usize, &t) });
    hook!(on_form_combo, |c, i, v| { c.form_combo(i as usize, v.max(0) as usize) });
    hook!(on_form_check, |c, i, v| { c.form_check(i as usize, v) });
    hook!(on_form_submit, |c| { c.form_submit() });
    hook!(on_form_cancel, |c| { c.form_cancel() });
    hook!(on_form_delete, |c| { c.form_delete() });
}

/// 起動時に保存先を開いて状態を読む。何もなければ初期データ（空の財布のみ）。
pub fn open_store() -> (FinanceState, Option<Store>, PathBuf) {
    let dir = data_dir();
    let path = dir.join("dmm.sqlite");
    match Store::open(&path) {
        Ok(mut s) => match s.load() {
            Ok(Some(state)) => (state, Some(s), dir),
            Ok(None) => (empty_state(), Some(s), dir),
            Err(err) => { eprintln!("データを読み込めませんでした: {err}"); (empty_state(), None, dir) }
        },
        Err(err) => { eprintln!("保存先を開けませんでした: {err}"); (empty_state(), None, dir) }
    }
}
