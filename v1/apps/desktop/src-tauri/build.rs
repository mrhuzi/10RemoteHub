fn main() {
    println!("cargo:rerun-if-changed=build.rs");
    tauri_build::build();
    link_static_vcruntime_msvc();
}

/// Statically link the MSVC VC runtime (`libcmt.lib` + `libvcruntime.lib`) while keeping the
/// Windows 10/11 inbox Universal CRT (`ucrt.lib`) dynamic, matching `static_vcruntime` 3.0.
///
/// `@tauri-apps/cli >= 2.12` stopped setting `STATIC_VCRUNTIME=true` (delegating to
/// `tauri-build >= 2.7`), which silently caused `tauri-build 2.6.3` to link `10RemoteHub.exe`
/// dynamically against `VCRUNTIME140.dll` and `VCRUNTIME140_1.dll`. Emitting these linker
/// directives directly here keeps MSRV 1.85 and prevents CLI/build-crate skew from regressing
/// static VC runtime linkage.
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
