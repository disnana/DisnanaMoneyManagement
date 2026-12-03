fn main() {
    // Windows の標準的な見た目（Fluent）で描画する。
    let config = slint_build::CompilerConfiguration::new().with_style("fluent".into());
    slint_build::compile_with_config("ui/app.slint", config).expect("Slint のコンパイルに失敗しました");
    println!("cargo:rerun-if-changed=ui");

    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("windows") {
        let mut res = winresource::WindowsResource::new();
        res.set("ProductName", "Disnana Money Management");
        res.set("FileDescription", "Disnana Money Management");
        res.set("LegalCopyright", "Disnana");
        if std::path::Path::new("assets/icon.ico").exists() {
            res.set_icon("assets/icon.ico");
        }
        let _ = res.compile();
    }
}
