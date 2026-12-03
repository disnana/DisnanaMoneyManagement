//! コントローラの操作（フォーム入力 → 保存 → 元に戻す）をウィンドウなしで検証する。
use dmm_core::*;
use dmm_desktop::controller::Ctl;
use dmm_desktop::platform::FilePlatform;
use dmm_store::Store;

fn ctl(dir: &std::path::Path) -> Ctl {
    let store = Store::open(&dir.join("dmm.sqlite")).unwrap();
    let mut c = Ctl::new(slint::Weak::default(), dmm_core::sample::sample_current(), Some(store), dir.to_path_buf(), Box::new(FilePlatform::new(dir.to_path_buf())));
    c.refresh();
    c
}
fn set(c: &mut Ctl, key: &str, text: &str) {
    let i = c.form.as_ref().unwrap().fields.iter().position(|f| f.key == key).unwrap();
    c.form_edit(i, text);
}
fn tmp(name: &str) -> std::path::PathBuf {
    let d = std::env::temp_dir().join(format!("dmm-test-{name}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&d);
    d
}

#[test]
fn add_edit_delete_undo_persist() {
    let dir = tmp("flow");
    let mut c = ctl(&dir);
    let before = c.state.transactions.len();
    c.new_tx();
    set(&mut c, "amount", "１,２００円");
    set(&mut c, "title", "テスト昼食");
    c.form_submit();
    assert!(c.form.is_none(), "{:?}", c.form.as_ref().map(|f| &f.error));
    assert_eq!(c.state.transactions.len(), before + 1);
    let id = c.sel_tx.clone().unwrap();
    assert_eq!(c.state.transactions[0].amount, 1200.0);

    c.edit_tx(&id);
    set(&mut c, "amount", "0");
    c.form_submit();
    assert!(c.form.as_ref().unwrap().error.contains("金額"));
    set(&mut c, "amount", "800");
    c.form_submit();
    assert_eq!(c.state.transactions[0].amount, 800.0);

    c.delete_selected();
    assert_eq!(c.state.transactions.len(), before);
    c.do_undo();
    assert_eq!(c.state.transactions.len(), before + 1);
    c.do_undo();
    c.do_undo();
    assert_eq!(c.state.transactions.len(), before);

    // 再読み込みしても保存した内容が残る
    c.do_redo();
    drop(c);
    let mut store = Store::open(&dir.join("dmm.sqlite")).unwrap();
    assert_eq!(store.load().unwrap().unwrap().transactions.len(), before + 1);
}

#[test]
fn business_income_and_tax_settings() {
    let dir = tmp("tax");
    let mut c = ctl(&dir);
    c.new_tx();
    let ki = c.form.as_ref().unwrap().fields.iter().position(|f| f.key == "kind").unwrap();
    c.form_combo(ki, 1);
    let bi = c.form.as_ref().unwrap().fields.iter().position(|f| f.key == "business").unwrap();
    c.form_check(bi, true);
    set(&mut c, "amount", "100000");
    set(&mut c, "title", "案件A");
    set(&mut c, "withholding", "10210");
    c.form_submit();
    assert!(c.form.is_none());
    let t = &c.state.transactions[0];
    assert_eq!(t.income_tax_category, Some(IncomeTaxCategory::Business));
    assert_eq!(t.withholding_tax, Some(10210.0));
    assert_eq!(t.scope, Some(TransactionScope::Business));

    c.tax_form();
    set(&mut c, "social", "300000");
    c.form_submit();
    assert_eq!(c.settings.tax_for(c.tax_year, None).social_insurance, 300000.0);
}

#[test]
fn account_delete_blocked_when_used_and_restore_roundtrip() {
    let dir = tmp("acct");
    let mut c = ctl(&dir);
    let used = c.state.transactions[0].account_id.clone();
    c.edit_account(&used);
    c.form_delete();
    assert!(c.form.as_ref().unwrap().error.contains("取引がある口座"));
    c.form_cancel();

    c.export_backup();
    let file = std::fs::read_dir(dir.join("exports")).unwrap().next().unwrap().unwrap().path();
    let text = std::fs::read_to_string(&file).unwrap();
    c.clear_all();
    c.form_submit();
    assert_eq!(c.state.transactions.len(), 0);

    let platform = FilePlatform::new(dir.clone());
    *platform.import.borrow_mut() = Some((file, text));
    c.platform = Box::new(platform);
    c.import_backup();
    c.form_submit();
    assert!(c.state.transactions.len() > 10);
    assert!(dir.join("backups").read_dir().unwrap().count() >= 2);
}

#[test]
fn monemy_two_step_import_skips_duplicates() {
    let dir = tmp("monemy");
    let mut c = ctl(&dir);
    let csv = "日付,区分,項目,収入金額,支出金額,内容,メモ\n2026-11-02,支出,食費,,1500,スーパー,\n2026-11-03,収入,給与,200000,,給与,\n";
    for round in 0..2 {
        let p = FilePlatform::new(dir.clone());
        *p.import.borrow_mut() = Some((dir.join("m.csv"), csv.to_string()));
        c.platform = Box::new(p);
        c.import_monemy();
        if c.form.is_none() { panic!("{}", c.notice); }
        c.form_submit();
        c.form_submit();
        if round == 0 { assert!(c.notice.contains("2 件"), "{}", c.notice); }
    }
    let n = c.state.transactions.iter().filter(|t| t.monemy_source.is_some()).count();
    assert_eq!(n, 2);
}
