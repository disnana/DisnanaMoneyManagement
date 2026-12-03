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
    (ui, ctl)
}
