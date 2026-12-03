//! 画面に表示するデータの組み立て（コアの計算結果 → Slint のモデル）。
use crate::controller::Ctl;
use crate::util::{color, pct};
use crate::{Bar, Data, Row, Share, TxRow};
use dmm_core::advances::*;
use dmm_core::categories::*;
use dmm_core::credit_card::*;
use dmm_core::format::*;
use dmm_core::holidays::japanese_holiday;
use dmm_core::ledgers::*;
use dmm_core::metrics::*;
use dmm_core::ops::*;
use dmm_core::planning::*;
use dmm_core::purchase_plan::*;
use dmm_core::search::search_transactions;
use dmm_core::tax::*;
use dmm_core::*;
use slint::{ComponentHandle, ModelRc, SharedString, VecModel};

pub fn row(id: &str, a: &str, b: &str, c: &str, d: &str, e: &str, tone: i32) -> Row {
    Row { id: id.into(), a: a.into(), b: b.into(), c: c.into(), d: d.into(), e: e.into(), tone, bar: 0.0, selected: false }
}

fn model<T: Clone + 'static>(v: Vec<T>) -> ModelRc<T> {
    ModelRc::new(VecModel::from(v))
}

fn signed(v: f64) -> String {
    if v > 0.0 { format!("+{}", format_jpy(v)) } else { format_jpy(v) }
}

/// ドーナツの1スライス（中心 50,50 / 半径 50 の 100x100 座標）を SVG パスで返す。
fn slice_path(from: f64, frac: f64) -> String {
    let frac = frac.clamp(0.0, 1.0);
    if frac <= 0.0 { return String::new(); }
    let pt = |t: f64| { let a = t * std::f64::consts::TAU - std::f64::consts::FRAC_PI_2; (50.0 + 50.0 * a.cos(), 50.0 + 50.0 * a.sin()) };
    if frac >= 0.9999 {
        return "M50 0 A50 50 0 1 1 50 100 A50 50 0 1 1 50 0 Z".into();
    }
    let (x1, y1) = pt(from);
    let (x2, y2) = pt(from + frac);
    format!("M50 50 L{x1:.3} {y1:.3} A50 50 0 {} 1 {x2:.3} {y2:.3} Z", if frac > 0.5 { 1 } else { 0 })
}

fn shares(list: &[metrics::CategoryShare], limit: usize) -> Vec<Share> {
    let mut out: Vec<Share> = list.iter().take(limit).map(|c| Share { name: c.name.as_str().into(), color: color(&c.color), amount: format_jpy(c.amount).into(), pct: pct(c.share).into(), ratio: c.share as f32, from: 0.0, path: "".into() }).collect();
    if list.len() > limit {
        let rest: f64 = list[limit..].iter().map(|c| c.amount).sum();
        let share: f64 = list[limit..].iter().map(|c| c.share).sum();
        out.push(Share { name: "その他".into(), color: color("#94A3B8"), amount: format_jpy(rest).into(), pct: pct(share).into(), ratio: share as f32, from: 0.0, path: "".into() });
    }
    let mut from = 0.0;
    for s in out.iter_mut() { s.from = from as f32; s.path = slice_path(from, s.ratio as f64).into(); from += s.ratio as f64; }
    out
}

impl Ctl {
    pub fn scoped(&self) -> FinanceState {
        filter_ledger(&self.state, self.ledger.as_deref())
    }

    /// 「すべて」+ 元帳の並び。
    pub fn ledger_choices(&self) -> Vec<(Option<String>, String)> {
        let mut v = vec![(None, "すべて".to_string())];
        v.extend(ordered_ledgers(&self.state).into_iter().map(|l| (Some(l.id), l.name)));
        v
    }

    pub fn refresh(&self) {
        let Some(ui) = self.ui.upgrade() else { return };
        let d = ui.global::<Data>();
        let scoped = self.scoped();
        let balances = compute_account_balances(&self.state);
        self.refresh_header(&d, &balances, &scoped);
        self.refresh_dashboard(&d, &scoped, &balances);
        self.refresh_transactions_in(&d);
        self.refresh_accounts(&d, &scoped, &balances);
        self.refresh_planning(&d, &scoped, &balances);
        self.refresh_tax(&d, &scoped);
        self.refresh_settings(&d);
        self.refresh_form(&d);
    }

    pub fn refresh_header(&self, d: &Data, balances: &std::collections::HashMap<String, f64>, scoped: &FinanceState) {
        d.set_view(self.view);
        d.set_month_label(month_label(&self.month).into());
        let choices = self.ledger_choices();
        d.set_ledger_names(model(choices.iter().map(|(_, n)| SharedString::from(n.as_str())).collect()));
        d.set_ledger_index(choices.iter().position(|(id, _)| *id == self.ledger).unwrap_or(0) as i32);
        d.set_can_undo(!self.undo.is_empty());
        d.set_can_redo(!self.redo.is_empty());
        d.set_notice(self.notice.as_str().into());
        d.set_db_path(self.dir.join("dmm.sqlite").display().to_string().into());
        let assets: f64 = scoped.accounts.iter().map(|a| balances.get(&a.id).copied().unwrap_or(0.0)).sum();
        d.set_status(format!("取引 {}件 ・ 口座 {} ・ 総資産 {} ・ 自動保存済み", scoped.transactions.len(), scoped.accounts.len(), format_jpy(assets)).into());
    }

    fn refresh_dashboard(&self, d: &Data, scoped: &FinanceState, balances: &std::collections::HashMap<String, f64>) {
        let m = compute_month_metrics(scoped, &self.month);
        let prev = compute_month_cash_flow(&scoped.transactions, &shift_month(&self.month, -1));
        d.set_kpi_income(format_jpy(m.cash.income).into());
        d.set_kpi_income_sub(if prev.income > 0.0 { format!("前月比 {:+.1}%", (m.cash.income - prev.income) / prev.income * 100.0) } else { "前月のデータなし".into() }.into());
        d.set_kpi_expense(format_jpy(m.cash.expense).into());
        let biz: f64 = month_transactions(&scoped.transactions, &self.month).filter(|t| is_own_flow(t)).map(deductible_business_amount).sum();
        d.set_kpi_expense_sub(format!("うち事業経費 {}", format_jpy(biz)).into());
        d.set_kpi_net(signed(m.cash.net).into());
        d.set_kpi_net_sub(if m.cash.income > 0.0 { format!("貯蓄率 {:.1}%", m.cash.net / m.cash.income * 100.0) } else { "収入なし".into() }.into());
        d.set_kpi_net_tone(if m.cash.net < 0.0 { 2 } else { 0 });
        let assets: f64 = scoped.accounts.iter().map(|a| balances.get(&a.id).copied().unwrap_or(0.0)).sum();
        let unpaid: f64 = scoped.accounts.iter().filter(|a| a.kind == AccountType::Credit).map(|a| (-balances.get(&a.id).copied().unwrap_or(0.0)).max(0.0)).sum();
        d.set_kpi_assets(format_jpy(assets).into());
        d.set_kpi_assets_sub(format!("カード未払い {}", format_jpy(unpaid)).into());

        let months = recent_months(&self.month, 12);
        let flows: Vec<(String, CashFlow)> = months.iter().map(|k| (k.clone(), compute_month_cash_flow(&scoped.transactions, k))).collect();
        let max = flows.iter().map(|(_, f)| f.income.max(f.expense)).fold(0.0, f64::max).max(1.0);
        d.set_trend(model(flows.iter().map(|(k, f)| Bar {
            label: format!("{}月", k[5..].trim_start_matches('0')).into(),
            income: (f.income / max) as f32, expense: (f.expense / max) as f32,
            income_text: format_jpy(f.income).into(), expense_text: format_jpy(f.expense).into(),
        }).collect()));
        d.set_expense_shares(model(shares(&m.category_breakdown, 7)));
        d.set_income_shares(model(shares(&m.income_category_breakdown, 7)));
        d.set_an_income(format_jpy(m.cash.income).into());
        d.set_an_expense(format_jpy(m.cash.expense).into());
        d.set_an_net(signed(m.cash.net).into());
        d.set_an_expense_rows(model(m.category_breakdown.iter().map(|c| {
            let mut r = row(&c.name, "", &c.name, &pct(c.share), "", &format_jpy(c.amount), 0);
            r.bar = c.share as f32;
            r
        }).collect()));

        let ov = budget_overview(&self.state, &self.month, self.ledger.as_deref(), &[]);
        d.set_budget_rows(model(ov.items.iter().map(|i| {
            let mut r = row(&i.category_id, "", &i.name, "", "", &format!("{} / {}", format_jpy(i.spent), format_jpy(i.limit)), if i.over { 2 } else { 0 });
            r.bar = (i.spent / i.limit.max(1.0)) as f32;
            r
        }).collect()));

        let today = today_string();
        let mut cards = Vec::new();
        let mut todos = Vec::new();
        for a in scoped.accounts.iter().filter(|a| a.kind == AccountType::Credit) {
            let s = compute_credit_card_summary(a, &self.state.transactions, balances.get(&a.id).copied().unwrap_or(0.0), &self.month);
            let warn = payment_warning(&s, &today, None);
            cards.push(row(&a.id, "", &a.name, "", &format!("{}日引落", day_label(a.payment_day).trim_end_matches('日')), &format_jpy(s.this_month_remaining), if warn.is_some() { 4 } else { 0 }));
            if let Some(days) = warn {
                todos.push(row(&format!("acct:{}", a.id), "", &format!("{} の引落まであと{}日（{}）", a.name, days, format_jpy(s.this_month_remaining)), "", "", "", 4));
            }
        }
        d.set_card_rows(model(cards));
        let adv = pending_advances(&scoped.transactions);
        if !adv.is_empty() {
            todos.push(row("nav:4:4", "", &format!("立替の回収待ち {}件（{}）", adv.len(), format_jpy(adv.iter().map(|t| t.amount).sum())), "", "", "", 4));
        }
        if ov.over_count > 0 {
            todos.push(row("nav:4:0", "", &format!("予算を超えたカテゴリが{}件あります", ov.over_count), "", "", "", 2));
        }
        let pending_rec = scoped.recurring_items.iter().filter(|r| r.is_active && !self.recorded_this_month(&r.id)).count();
        if pending_rec > 0 {
            todos.push(row("nav:4:3", "", &format!("今月まだ記録していない定期項目が{}件あります", pending_rec), "", "", "", 4));
        }
        let year: i32 = self.month[..4].parse().unwrap_or(2026);
        let issues = audit_business(&scoped.transactions.iter().filter(|t| t.date.starts_with(&format!("{year}-"))).cloned().collect::<Vec<_>>());
        if !issues.is_empty() {
            todos.push(row("nav:5:5", "", &format!("申告前チェックに{}件の指摘があります（税務）", issues.len()), "", "", "", 4));
        }
        d.set_todo_rows(model(todos));
    }

    pub fn recorded_this_month(&self, recurring_id: &str) -> bool {
        let p = format!("{}-", self.month);
        self.state.transactions.iter().any(|t| t.recurring_id.as_deref() == Some(recurring_id) && t.date.starts_with(&p))
    }

    pub fn tx_description(&self, t: &Transaction) -> (String, String) {
        let names = account_names(&self.state);
        let custom = self.state.custom_categories.as_deref();
        let acct = names.get(&t.account_id).cloned().unwrap_or_else(|| "不明な口座".into());
        let account = match t.to_account_id.as_ref().and_then(|id| names.get(id)) {
            Some(to) => format!("{acct} → {to}"),
            None => acct,
        };
        (get_category(&t.category_id, custom).name, account)
    }

    pub fn refresh_transactions(&self) {
        let Some(ui) = self.ui.upgrade() else { return };
        self.refresh_transactions_in(&ui.global::<Data>());
    }

    fn refresh_transactions_in(&self, d: &Data) {
        let scoped = self.scoped();
        let names = account_names(&self.state);
        let custom = self.state.custom_categories.as_deref();
        let query = self.search.trim();
        let list: Vec<Transaction> = if query.is_empty() {
            month_transactions(&scoped.transactions, &self.month).cloned().collect()
        } else {
            search_transactions(&scoped.transactions, query, custom, &names).into_iter().cloned().collect()
        };
        let groups = group_by_date(&list);
        let mut rows: Vec<TxRow> = Vec::with_capacity(list.len() + groups.len());
        for g in &groups {
            let hol = japanese_holiday(&g.date).map(|h| format!("（{h}）")).unwrap_or_default();
            let mut head = format!("{} {}{}", full_date(&g.date), weekday_ja(parse_ymd(&g.date).unwrap_or_default()), hol);
            if g.cash.income > 0.0 { head += &format!("　収入 {}", format_jpy(g.cash.income)); }
            if g.cash.expense > 0.0 { head += &format!("　支出 {}", format_jpy(g.cash.expense)); }
            rows.push(TxRow { id: "".into(), date: "".into(), title: head.into(), category: "".into(), account: "".into(), amount: "".into(), income: false, biz: false, header: true, selected: false });
            for t in &g.items {
                let (cat, acct) = self.tx_description(t);
                rows.push(TxRow {
                    id: t.id.as_str().into(), date: t.date[5..].replace('-', "/").into(), title: t.title.as_str().into(), category: cat.into(), account: acct.into(),
                    amount: format_signed_jpy(if t.kind == TransactionType::Expense { effective_outflow(t) } else { t.amount }, t.kind).into(),
                    income: t.kind == TransactionType::Income, biz: t.scope == Some(TransactionScope::Business),
                    header: false, selected: self.sel_tx.as_deref() == Some(t.id.as_str()),
                });
            }
        }
        d.set_txs(model(rows));
        d.set_tx_count(if query.is_empty() { format!("{} 件（{}）", list.len(), month_label(&self.month)) } else { format!("検索結果 {} 件（全期間）", list.len()) }.into());
        d.set_has_selection(false);
        d.set_d_lines(model(vec![]));
        if let Some(t) = self.sel_tx.as_ref().and_then(|id| self.state.transactions.iter().find(|t| &t.id == id)) {
            d.set_has_selection(true);
            d.set_d_amount(format_signed_jpy(t.amount, t.kind).into());
            d.set_d_tone(match t.kind { TransactionType::Income => 1, TransactionType::Expense => 0, TransactionType::Transfer => 3 });
            d.set_d_title(t.title.as_str().into());
            let (cat, acct) = self.tx_description(t);
            let mut lines = vec![row("", "日付", &format!("{} {}", full_date(&t.date), parse_ymd(&t.date).map(weekday_ja).unwrap_or("")), "", "", "", 0)];
            let kind = match t.kind { TransactionType::Expense => "支出", TransactionType::Income => "収入", TransactionType::Transfer => "振替" };
            lines.push(row("", "種別", kind, "", "", "", 0));
            if t.kind != TransactionType::Transfer { lines.push(row("", "カテゴリ", &cat, "", "", "", 0)); }
            lines.push(row("", "口座", &acct, "", "", "", 0));
            if let Some(p) = t.point_used.filter(|p| *p > 0.0) { lines.push(row("", "ポイント充当", &format_jpy(p), "", "", "", 0)); }
            if t.kind == TransactionType::Transfer && transfer_total_fees(t) > 0.0 { lines.push(row("", "手数料", &format_jpy(transfer_total_fees(t)), "", "", "", 0)); }
            if t.scope == Some(TransactionScope::Business) {
                lines.push(row("", "区分", &format!("事業・{}%", t.business_ratio.unwrap_or(100.0)), "", "", "", 0));
                lines.push(row("", "経費算入", &format_jpy(deductible_business_amount(t)), "", "", "", 0));
            }
            if let Some(s) = &t.accounting_subject { lines.push(row("", "勘定科目", s, "", "", "", 0)); }
            if let Some(s) = &t.counterparty { lines.push(row("", "取引先", s, "", "", "", 0)); }
            if let Some(c) = t.income_tax_category { lines.push(row("", "所得区分", income_tax_label(c), "", "", "", 0)); }
            if let Some(w) = t.withholding_tax.filter(|w| *w > 0.0) { lines.push(row("", "源泉徴収", &format_jpy(w), "", "", "", 0)); }
            if let Some(a) = &t.advance { lines.push(row("", "立替", &format!("{}{}", a.for_whom, a.reimbursed_at.as_ref().map(|d| format!("（{d} 回収済み）")).unwrap_or_else(|| "（未回収）".into())), "", "", "", 4)); }
            if let Some(m) = t.memo.as_ref().filter(|m| !m.is_empty()) { lines.push(row("", "メモ", m, "", "", "", 0)); }
            d.set_d_lines(model(lines));
        }
    }

    fn refresh_accounts(&self, d: &Data, scoped: &FinanceState, balances: &std::collections::HashMap<String, f64>) {
        let ledgers = get_ledgers(&self.state);
        let total: f64 = scoped.accounts.iter().map(|a| balances.get(&a.id).copied().unwrap_or(0.0)).sum();
        d.set_accounts_total(format_jpy(total).into());
        d.set_accounts(model(scoped.accounts.iter().map(|a| {
            let bal = balances.get(&a.id).copied().unwrap_or(0.0);
            let mut r = row(&a.id, &account_ledger(a, &ledgers).name, &a.name, account_type_label(a.kind), usage_label(a.usage_scope.unwrap_or(UsageScope::Personal)), &format_jpy(bal), if bal < 0.0 { 2 } else { 0 });
            r.selected = self.sel_account.as_deref() == Some(a.id.as_str());
            r
        }).collect()));
        let mut lines = Vec::new();
        let mut title = "口座の詳細".to_string();
        if let Some(a) = self.sel_account.as_ref().and_then(|id| self.state.accounts.iter().find(|a| &a.id == id)) {
            let bal = balances.get(&a.id).copied().unwrap_or(0.0);
            title = format!("{}（{}）", a.name, account_type_label(a.kind));
            lines.push(row("", "", "現在の残高", "", "", &format_jpy(bal), if bal < 0.0 { 2 } else { 0 }));
            lines.push(row("", "", "開始残高", "", "", &format_jpy(a.initial_balance), 3));
            let n = self.state.transactions.iter().filter(|t| t.account_id == a.id || t.to_account_id.as_deref() == Some(a.id.as_str())).count();
            lines.push(row("", "", "取引の件数", "", "", &format!("{n}件"), 3));
            if a.kind == AccountType::Credit {
                let s = compute_credit_card_summary(a, &self.state.transactions, bal, &self.month);
                lines.push(row("", "", &format!("{} の請求（{}）", month_label(&s.current_month_key), cycle_range_label(&s.current_month_key, a.closing_day.unwrap_or(31.0), a.payment_month_offset.unwrap_or(1.0) as i32)), "", "", &format_jpy(s.this_month_gross), 0));
                lines.push(row("", "", "　うち支払済み", "", "", &format_jpy(s.this_month_settled), 3));
                lines.push(row("", "", "　未払い", "", "", &format_jpy(s.this_month_remaining), if s.this_month_remaining > 0.0 { 4 } else { 0 }));
                lines.push(row("", "", &format!("{} の請求", month_label(&s.next_month_key)), "", "", &format_jpy(s.next_month_gross), 0));
                lines.push(row("", "", "未払い残高（合計）", "", "", &format_jpy(s.total_unpaid_balance), 0));
                if s.credit_limit > 0.0 {
                    lines.push(row("", "", "利用可能額", "", "", &format_jpy(s.available_credit), 0));
                    lines.push(row("", "", "利用率", "", "", &pct(s.utilization_ratio), if s.utilization_ratio > 0.8 { 2 } else { 0 }));
                }
                lines.push(row("", "", "引落日", "", "", &day_label(a.payment_day), 3));
            }
        }
        d.set_card_title(title.into());
        d.set_card_detail(model(lines));
    }

    fn refresh_planning(&self, d: &Data, scoped: &FinanceState, balances: &std::collections::HashMap<String, f64>) {
        let today = today_string();
        let custom = self.state.custom_categories.as_deref();
        let ov = budget_overview(&self.state, &self.month, self.ledger.as_deref(), &[]);
        d.set_plan_budgets(model(ov.items.iter().map(|i| {
            let mut r = row(&i.category_id, "", &i.name, &pct(i.spent / i.limit.max(1.0)), &format_jpy((i.limit - i.spent).max(0.0)), &format!("{} / {}", format_jpy(i.spent), format_jpy(i.limit)), if i.over { 2 } else { 0 });
            r.bar = (i.spent / i.limit.max(1.0)) as f32;
            r
        }).collect()));
        d.set_plan_goals(model(scoped.savings_goals.iter().map(|g| {
            let p = plan_savings(g, &today);
            let due = g.target_date.clone().map(|t| if p.overdue { format!("{t}（期限超過）") } else { t }).unwrap_or_else(|| "期限なし".into());
            let need = p.monthly_required.map(|m| format!("月 {}", format_jpy(m))).unwrap_or_else(|| "—".into());
            let mut r = row(&g.id, "", &g.title, &due, &need, &format!("{} / {}", format_jpy(g.current_amount), format_jpy(g.target_amount)), if p.overdue { 2 } else { 0 });
            r.bar = (g.current_amount / g.target_amount.max(1.0)) as f32;
            r
        }).collect()));
        let groups = group_purchases(scoped.purchase_candidates.as_deref().unwrap_or(&[]));
        let mut purchases = Vec::new();
        for (label, list, tone) in [("候補", &groups.candidates, 0), ("購入予定", &groups.confirmed, 1), ("購入済み", &groups.purchased, 3)] {
            for p in list {
                let when = p.planned_date.clone().or(p.purchased_at.clone()).unwrap_or_else(|| month_label(&p.month));
                let plan = p.installment.as_ref().and_then(|i| installment_plan(p.amount, i.count as i32, i.annual_rate_pct)).map(|ip| format!("{}回 月{}", ip.schedule.len(), format_jpy(ip.monthly))).unwrap_or_else(|| "一括".into());
                let title = format!("{}{}", p.title, p.priority.map(|n| format!("（{}）", priority_label(n))).unwrap_or_default());
                purchases.push(row(&p.id, label, &title, &when, &plan, &format_jpy(p.amount), tone));
            }
        }
        d.set_plan_purchases(model(purchases));
        let names = account_names(&self.state);
        d.set_plan_recurring(model(scoped.recurring_items.iter().map(|r| {
            let rec = self.recorded_this_month(&r.id);
            row(&r.id, &day_label(Some(r.day_of_month)), &r.title, names.get(&r.account_id).map(String::as_str).unwrap_or("不明な口座"), if !r.is_active { "停止中" } else if rec { "記録済み" } else { "未記録" }, &format_signed_jpy(r.amount, r.kind), if r.kind == TransactionType::Income { 1 } else { 0 })
        }).collect()));
        d.set_plan_advances(model(pending_advances(&scoped.transactions).into_iter().map(|t| {
            row(&t.id, &t.date, &t.title, t.advance.as_ref().map(|a| a.for_whom.as_str()).unwrap_or(""), "未回収", &format_jpy(t.amount), 4)
        }).collect()));
        let net = average_monthly_net(&self.state, &self.month, 3, self.ledger.as_deref());
        d.set_plan_hint(match d.get_plan_tab() {
            0 => "カテゴリごとの月額上限です。今月の支出と比べて、超過は赤で表示します。".to_string(),
            1 => "目標額・期限・毎月の積立から、必要な月額を計算します。".to_string(),
            2 => {
                let bank: f64 = scoped.accounts.iter().filter(|a| a.kind == AccountType::Bank).map(|a| balances.get(&a.id).copied().unwrap_or(0.0)).sum();
                format!("直近3か月の平均収支は月 {}。銀行口座の残高は合計 {}。", signed(net), format_jpy(bank))
            }
            3 => "毎月決まった収支です。ダブルクリックで今月分を取引として記録できます。".to_string(),
            _ => "立て替えた支出は収支に含めず、回収したときに入金として記録します。".to_string(),
        }.into());
        let _ = custom;
    }

    pub fn tax_scope_txs(&self, scoped: &FinanceState) -> Vec<Transaction> {
        let p = format!("{}-", self.tax_year);
        scoped.transactions.iter().filter(|t| t.date.starts_with(&p)).cloned().collect()
    }

    fn refresh_tax(&self, d: &Data, scoped: &FinanceState) {
        let txs = self.tax_scope_txs(scoped);
        let custom = self.state.custom_categories.as_deref();
        let s = compute_tax_summary(&txs, custom);
        d.set_tax_year(format!("{}年 ・ {}", self.tax_year, self.ledger_name()).into());
        d.set_tax_income(format_jpy(s.total_income).into());
        d.set_tax_expense(format_jpy(s.total_deductible_expense).into());
        d.set_tax_net(format_jpy(s.estimated_business_net).into());
        d.set_tax_withholding(format_jpy(s.total_withholding).into());
        d.set_tax_income_rows(model(s.income_by_tax_category.iter().map(|l| row("", "", income_line_label(l), &format!("{}件", l.count), &format_jpy(l.withholding), &format_jpy(l.amount), 0)).collect()));
        d.set_tax_subject_rows(model(s.expense_by_subject.iter().map(|l| row("", "", &l.subject, &format!("{}件", l.count), &format_jpy(l.gross), &format_jpy(l.deductible), 0)).collect()));
        let monthly = monthly_business(&txs, self.tax_year);
        d.set_tax_monthly(model(monthly.iter().map(|m| row("", &format!("{}月", m.month), "", "", &format_jpy(m.expenses), &format_jpy(m.sales), 0)).chain(std::iter::once({
            let (sales, exp): (f64, f64) = (monthly.iter().map(|m| m.sales).sum(), monthly.iter().map(|m| m.expenses).sum());
            row("", "合計", "", "", &format_jpy(exp), &format_jpy(sales), 1)
        })).collect()));

        let params = self.settings.tax_for(self.tax_year, self.ledger.as_deref());
        let salary = s.income_by_tax_category.iter().find(|l| l.key == IncomeTaxCategory::Salary).map(|l| l.amount).unwrap_or(0.0);
        let salary_income = (salary - salary_income_deduction(salary)).max(0.0);
        let blue = [BlueDeduction::None, BlueDeduction::Ten, BlueDeduction::FiftyFive, BlueDeduction::SixtyFive][params.blue.min(3)];
        let est = estimate_income_tax(&IncomeTaxInput {
            business_net: s.estimated_business_net, other_income: salary_income, blue, social_insurance: params.social_insurance,
            other_deductions: params.other_deductions, withholding: s.total_withholding, basic_deduction_override: params.basic_override,
        });
        let mut er = vec![
            row("", "", "事業・雑所得（収入 − 経費）", "", "", &format_jpy(s.estimated_business_net), 0),
            row("", "", "　青色申告特別控除", "", "", &format!("-{}", format_jpy(est.blue_deduction)), 3),
            row("", "", "給与所得（給与収入 − 給与所得控除）", "", "", &format_jpy(salary_income), 0),
            row("", "", "合計所得金額", "", "", &format_jpy(est.total_income), 0),
            row("", "", &format!("基礎控除{}", if params.basic_override.is_some() { "（手入力）" } else { "（自動）" }), "", "", &format!("-{}", format_jpy(est.basic_deduction)), 3),
            row("", "", "社会保険料控除", "", "", &format!("-{}", format_jpy(est.social_insurance)), 3),
            row("", "", "その他の所得控除", "", "", &format!("-{}", format_jpy(est.other_deductions)), 3),
            row("", "", "課税所得", "", "", &format_jpy(est.taxable_income), 0),
            row("", "", "所得税", "", "", &format_jpy(est.tax), 0),
            row("", "", "復興特別所得税（2.1%）", "", "", &format_jpy(est.reconstruction_tax), 0),
            row("", "", "所得税及び復興特別所得税", "", "", &format_jpy(est.total_tax), 0),
            row("", "", "源泉徴収済みの税額", "", "", &format!("-{}", format_jpy(est.withholding)), 3),
        ];
        er.push(if est.balance >= 0.0 { row("", "", "納付する見込み", "", "", &format_jpy(est.balance), 2) } else { row("", "", "還付される見込み", "", "", &format_jpy(-est.balance), 1) });
        d.set_tax_estimate(model(er));
        d.set_tax_note(format!("{}年分・{}の概算です。左の「元帳」を切り替えると元帳ごとの税務になります。控除額は「前提を編集」で変更できます。税額は参考値で、申告前に税理士または国税庁の資料で確認してください。", self.tax_year, self.ledger_name()).into());

        let gross_sales: f64 = txs.iter().filter(|t| is_own_flow(t) && t.kind == TransactionType::Income && t.income_tax_category == Some(IncomeTaxCategory::Business)).map(|t| t.amount).sum();
        let method = match params.method {
            1 => ConsumptionMethod::General,
            2 => ConsumptionMethod::Simplified(SIMPLIFIED_RATES[params.simplified_type.min(5)]),
            3 => ConsumptionMethod::TwentyPercent,
            _ => ConsumptionMethod::Exempt,
        };
        let c = estimate_consumption_tax(gross_sales, s.total_deductible_expense, method);
        let method_name = ["免税事業者", "本則課税", &format!("簡易課税（第{}種）", params.simplified_type + 1), "2割特例（インボイス登録）"][params.method.min(3)].to_string();
        d.set_tax_consumption(model(vec![
            row("", "", "課税方式", "", "", &method_name, 3),
            row("", "", "課税売上（税込）", "", "", &format_jpy(c.taxable_sales), 0),
            row("", "", "売上に係る消費税額（10/110）", "", "", &format_jpy(c.sales_tax), 0),
            row("", "", "課税仕入（税込）", "", "", &format_jpy(c.purchases), 0),
            row("", "", "仕入に係る消費税額（10/110）", "", "", &format_jpy(c.purchase_tax), 0),
            if params.method == 0 { row("", "", "納付税額（免税事業者は納税義務なし）", "", "", &format_jpy(0.0), 3) } else { row("", "", "納付する消費税額（概算）", "", "", &format_jpy(c.payable), 2) },
        ]));
        let entries = journal_entries(&self.state, &txs);
        d.set_tax_journal(model(entries.iter().map(|e| row("", &e.date, &e.debit, &e.credit, &e.summary, &format_jpy(e.amount), 0)).collect()));
        d.set_tax_issues(model(audit_business(&txs).iter().map(|i| row(&i.tx_id, &i.date, &i.title, "", "", &i.message, 4)).collect()));

        // 決算書（損益計算書）
        let sales = s.estimated_business_net + s.total_deductible_expense;
        let mut pl = vec![row("", "", "売上（収入）金額", "", "", &format_jpy(sales), 1)];
        for l in &s.expense_by_subject { pl.push(row("", "", &format!("　{}", l.subject), &format!("{}件", l.count), "", &format!("-{}", format_jpy(l.deductible)), 0)); }
        pl.push(row("", "", "経費合計", "", "", &format!("-{}", format_jpy(s.total_deductible_expense)), 3));
        pl.push(row("", "", "差引金額（青色申告特別控除前）", "", "", &format_jpy(s.estimated_business_net), 0));
        pl.push(row("", "", "青色申告特別控除", "", "", &format!("-{}", format_jpy(est.blue_deduction)), 3));
        pl.push(row("", "", "所得金額", "", "", &format_jpy((s.estimated_business_net - est.blue_deduction).max(0.0)), 0));
        d.set_tax_pl(model(pl));

        // 申告までの流れ
        let issue_count = audit_business(&txs).len();
        let biz_n = txs.iter().filter(|t| t.scope == Some(TransactionScope::Business)).count();
        let has_params = self.settings.tax.contains_key(&crate::settings::Settings::tax_key(self.tax_year, self.ledger.as_deref()));
        let due = format!("{}年3月15日", self.tax_year + 1);
        let pay = if params.method == 0 { String::new() } else { format!("／消費税 {}", format_jpy(c.payable)) };
        d.set_tax_steps(model(vec![
            row("", "1", "取引を入力する", &format!("{}年の取引 {}件（うち事業 {}件）", self.tax_year, txs.len(), biz_n), if txs.is_empty() { "未入力" } else { "入力済み" }, "", if txs.is_empty() { 4 } else { 1 }),
            row("", "2", "抜け漏れを直す（税務 › 申告前チェック）", "取引先・勘定科目・按分の抜けを検出", &if issue_count == 0 { "OK".to_string() } else { format!("{issue_count}件 要確認") }, "", if issue_count == 0 { 1 } else { 4 }),
            row("", "3", "税の前提を入れる（右上「前提を編集」）", "青色控除・社会保険料・課税方式", if has_params { "設定済み" } else { "未設定（既定値で計算中）" }, "", if has_params { 1 } else { 4 }),
            row("", "4", "決算書と仕訳を確認する（決算書・仕訳帳タブ）", "仕訳CSVは会計ソフトへの持ち込みにも使えます", "確認", "", 3),
            row("", "5", "納める税額を確認する（所得税・消費税タブ）", &format!("所得税 {}{}", if est.balance >= 0.0 { format!("納付 {}", format_jpy(est.balance)) } else { format!("還付 {}", format_jpy(-est.balance)) }, pay), "確認", "", 3),
            row("", "6", "申告・納付する", &format!("e-Tax か税務署へ。申告期限は {due}（休日の場合は翌平日）"), "期限", "", 3),
        ]));
    }

    fn refresh_settings(&self, d: &Data) {
        d.set_scale_names(model(crate::controller::SCALES.iter().map(|s| SharedString::from(s.0)).collect()));
        d.set_scale_index(self.settings.ui_scale as i32);
        d.set_scale_info(self.scale_info().into());
        let ledgers = ordered_ledgers(&self.state);
        d.set_ledgers(model(ledgers.iter().map(|l| {
            let f = filter_ledger(&self.state, Some(&l.id));
            row(&l.id, usage_label(l.kind), &l.name, "", &format!("{}口座", f.accounts.len()), &format!("{}件", f.transactions.len()), 0)
        }).collect()));
        let custom = self.state.custom_categories.as_deref();
        let hidden = self.state.hidden_category_ids.as_deref().unwrap_or(&[]);
        let order = self.state.category_order.as_ref();
        let mut cats = Vec::new();
        for (kind, label) in [(CategoryKind::Expense, "支出"), (CategoryKind::Income, "収入")] {
            for c in ordered_categories(kind, custom, order.and_then(|o| if kind == CategoryKind::Income { o.income.as_deref() } else { o.expense.as_deref() }), Some(&[])) {
                let is_custom = custom.is_some_and(|l| l.iter().any(|x| x.id == c.id));
                cats.push(row(&c.id, label, &c.name, "", c.default_accounting_subject.as_deref().unwrap_or("—"), if hidden.contains(&c.id) { "非表示" } else if is_custom { "独自" } else { "標準" }, 3));
            }
        }
        d.set_categories(model(cats));
        d.set_settings_info(format!("保存先: {}\n取引 {} 件 ・ 口座 {} ・ 元帳 {} ・ 予算 {} ・ 貯蓄目標 {} ・ 定期項目 {}\n家計データはこのPCのSQLiteに保存されます。モバイル版と同じ形式です。",
            self.dir.join("dmm.sqlite").display(), self.state.transactions.len(), self.state.accounts.len(), get_ledgers(&self.state).len(),
            self.state.budgets.len(), self.state.savings_goals.len(), self.state.recurring_items.len()).into());
    }

    pub fn refresh_form(&self, d: &Data) {
        match &self.form {
            Some(f) => {
                d.set_form_title(f.title.as_str().into());
                d.set_form_fields(f.slint_fields());
                d.set_form_error(f.error.as_str().into());
                d.set_form_submit_text(f.submit_text.as_str().into());
                d.set_form_can_delete(f.can_delete);
                d.set_form_delete_text(f.delete_text.as_str().into());
                d.set_form_open(true);
            }
            None => d.set_form_open(false),
        }
    }
}
