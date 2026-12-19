// Links the app icon (icon.res, made from art/icon.svg by art/make_res.py) into the Windows .exe.
fn main() {
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("windows") {
        let dir = std::env::var("CARGO_MANIFEST_DIR").unwrap();
        println!("cargo:rustc-link-arg-bins={dir}/icon.res");
    }
    println!("cargo:rerun-if-changed=icon.res");
}
