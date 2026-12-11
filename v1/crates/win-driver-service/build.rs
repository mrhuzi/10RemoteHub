fn main() {
    println!("cargo:rerun-if-changed=build.rs");
    link_static_vcruntime_msvc();
}

/// Statically link the MSVC VC runtime (`libcmt.lib` + `libvcruntime.lib`) while keeping the
/// Windows 10/11 inbox Universal CRT (`ucrt.lib`) dynamic so `10RemoteHubDriverService.exe`
/// runs during NSIS post-install / uninstall even on clean Windows systems without VC++ Redist.
fn link_static_vcruntime_msvc() {
    if std::env::var("CARGO_CFG_TARGET_ENV").as_deref() != Ok("msvc") {
        return;
    }

    println!("cargo:rustc-link-arg-bins=/NODEFAULTLIB:libvcruntimed.lib");
    println!("cargo:rustc-link-arg-bins=/NODEFAULTLIB:vcruntime.lib");
    println!("cargo:rustc-link-arg-bins=/NODEFAULTLIB:vcruntimed.lib");
    println!("cargo:rustc-link-arg-bins=/NODEFAULTLIB:libcmtd.lib");
    println!("cargo:rustc-link-arg-bins=/NODEFAULTLIB:msvcrt.lib");
    println!("cargo:rustc-link-arg-bins=/NODEFAULTLIB:msvcrtd.lib");
    println!("cargo:rustc-link-arg-bins=/NODEFAULTLIB:libucrt.lib");
    println!("cargo:rustc-link-arg-bins=/NODEFAULTLIB:libucrtd.lib");
    println!("cargo:rustc-link-arg-bins=/DEFAULTLIB:libcmt.lib");
    println!("cargo:rustc-link-arg-bins=/DEFAULTLIB:libvcruntime.lib");
    println!("cargo:rustc-link-arg-bins=/DEFAULTLIB:ucrt.lib");
}
