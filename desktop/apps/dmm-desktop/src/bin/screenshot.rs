//! 画面を PNG に書き出す（ヘッドレス・ソフトウェア描画）。開発時の目視確認用。
//! 使い方: cargo run -p dmm-desktop --features screenshot --bin dmm-screenshot -- <出力フォルダ>
use dmm_desktop::{build, controller::Ctl, platform::FilePlatform, Data};
use slint::platform::software_renderer::{MinimalSoftwareWindow, RepaintBufferType, SoftwareRenderer};
use slint::platform::{Platform, WindowAdapter};
use slint::{ComponentHandle, PhysicalSize, Rgb8Pixel};
use std::rc::Rc;

struct Headless(Rc<MinimalSoftwareWindow>);
impl Platform for Headless {
    fn create_window_adapter(&self) -> Result<Rc<dyn WindowAdapter>, slint::PlatformError> {
        Ok(self.0.clone())
    }
}

fn shot(window: &MinimalSoftwareWindow, path: &std::path::Path) {
    let size = window.size();
    let (w, h) = (size.width, size.height);
    let mut buf = vec![Rgb8Pixel::default(); (w * h) as usize];
    window.request_redraw();
    window.draw_if_needed(|r: &SoftwareRenderer| {
        r.render(&mut buf, w as usize);
    });
    let raw: Vec<u8> = buf.iter().flat_map(|p| [p.r, p.g, p.b]).collect();
    image::save_buffer(path, &raw, w, h, image::ColorType::Rgb8).expect("png");
}

fn main() {
    let out = std::path::PathBuf::from(std::env::args().nth(1).unwrap_or_else(|| "shots".into()));
    std::fs::create_dir_all(&out).unwrap();
    let window = MinimalSoftwareWindow::new(RepaintBufferType::NewBuffer);
    window.set_size(PhysicalSize::new(1360, 840));
    slint::platform::set_platform(Box::new(Headless(window.clone()))).unwrap();
    let dir = std::env::temp_dir().join("dmm-shots");
    let _ = std::fs::remove_dir_all(&dir);
    let state = dmm_core::sample::sample_current();
    let mut ctl = Ctl::new(slint::Weak::default(), state, None, dir.clone(), Box::new(FilePlatform::new(dir)));
    ctl.settings.dark = None;
    let (ui, ctl) = build(ctl);
    ui.show().unwrap();
    let names = ["dashboard", "transactions", "accounts", "analytics", "planning", "tax", "settings"];
    for dark in [false, true] {
        ui.invoke_apply_theme(dark);
        for (i, n) in names.iter().enumerate() {
            {
                let mut c = ctl.borrow_mut();
                c.view = i as i32;
                if i == 1 { c.sel_tx = c.state.transactions.first().map(|t| t.id.clone()); }
                if i == 2 { c.sel_account = c.state.accounts.iter().find(|a| a.kind == dmm_core::AccountType::Credit).map(|a| a.id.clone()); }
                c.refresh();
            }
            if i == 5 { ui.global::<Data>().set_tax_tab(1); }
            shot(&window, &out.join(format!("{n}{}.png", if dark { "-dark" } else { "" })));
        }
    }
    ui.invoke_apply_theme(false);
    // 画面サイズごとの表示（WQHD は自動倍率、狭い幅は NavigationView 風にアイコンのみ）
    for (w, h, name) in [(2560u32, 1440u32, "wqhd"), (900, 620, "compact"), (700, 520, "narrow")] {
        window.set_size(PhysicalSize::new(w, h));
        for (i, n) in [(0, "dashboard"), (1, "transactions"), (3, "analytics")] {
            {
                let mut c = ctl.borrow_mut();
                c.view = i;
                c.apply_scale();
                c.refresh();
            }
            ui.window().dispatch_event(slint::platform::WindowEvent::Resized { size: slint::LogicalSize::new(w as f32 / ctl.borrow().applied_scale, h as f32 / ctl.borrow().applied_scale) });
            shot(&window, &out.join(format!("{name}-{n}.png")));
        }
    }
    window.set_size(PhysicalSize::new(1360, 840));
    ctl.borrow_mut().apply_scale();
    ctl.borrow_mut().view = 1;
    ctl.borrow_mut().new_tx();
    ctl.borrow().refresh();
    shot(&window, &out.join("form.png"));
}
