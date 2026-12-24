fn main() {
    println!("cargo:rerun-if-changed=build.rs");
    #[cfg(windows)]
    {
        println!("cargo:rerun-if-changed=resources/icon.ico");
        println!("cargo:rerun-if-env-changed=CALMOS_VERSION");
        let mut exe = winresource::WindowsResource::new();
        exe.set_icon("resources/icon.ico").set("ProductName", "CalmOS").set("FileDescription", "CalmOS");
        if let Ok(version) = std::env::var("CALMOS_VERSION") {
            exe.set("ProductVersion", &version).set("FileVersion", &version);
        }
        exe.compile().expect("the icon goes into the program");
    }
}
