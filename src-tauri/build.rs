// Rebuild when anything that gets baked into the binary changes.
//
// tauri-build tracks tauri.conf.json itself, but not frontendDist, and cargo
// reuses the previous build script output unless a tracked file moves. That made
// frontend edits look like no-ops: the old assets stayed embedded and even a
// window-config change did not take effect.
fn main() {
    println!("cargo:rerun-if-changed=../src");
    println!("cargo:rerun-if-changed=tauri.conf.json");
    // The capability list is embedded too, and a stale copy silently removes
    // plugin permissions.
    println!("cargo:rerun-if-changed=capabilities");
    tauri_build::build()
}
