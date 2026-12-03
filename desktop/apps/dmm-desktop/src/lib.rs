slint::include_modules!();

pub mod controller;
pub mod forms;
pub mod platform;
pub mod settings;
pub mod util;
pub mod views;

use std::cell::RefCell;
use std::rc::Rc;

/// ウィンドウを作り、保存先から読み込んで表示を整える。
pub fn build(ctl: controller::Ctl) -> (App, Rc<RefCell<controller::Ctl>>) {
    let ui = App::new().expect("ウィンドウを作成できませんでした");
    let dark = ctl.settings.dark;
    let ctl = Rc::new(RefCell::new(ctl));
    ctl.borrow_mut().ui = slint::ComponentHandle::as_weak(&ui);
    controller::wire(&ctl, &ui);
    if let Some(d) = dark { ui.invoke_apply_theme(d); }
    ctl.borrow().refresh();
    // 表示の大きさを定期的に確認（ウィンドウの広さが変わったら自動倍率を更新）
    let timer = slint::Timer::default();
    let tick = ctl.clone();
    timer.start(slint::TimerMode::Repeated, std::time::Duration::from_millis(300), move || {
        if let Ok(mut c) = tick.try_borrow_mut() {
            let before = c.applied_scale;
            c.apply_scale();
            if c.applied_scale != before { c.refresh(); }
        }
    });
    std::mem::forget(timer);
    (ui, ctl)
}
