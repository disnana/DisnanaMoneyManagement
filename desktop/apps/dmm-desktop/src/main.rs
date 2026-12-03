#![cfg_attr(all(windows, not(debug_assertions)), windows_subsystem = "windows")]
use dmm_desktop::{build, controller::{open_store, Ctl}, platform};
use slint::ComponentHandle;

fn main() {
    let (state, store, dir) = open_store();
    let ctl = Ctl::new(slint::Weak::default(), state, store, dir, platform::native());
    let (ui, _ctl) = build(ctl);
    ui.run().expect("ウィンドウを表示できませんでした");
}
