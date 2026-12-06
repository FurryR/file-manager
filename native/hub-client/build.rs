fn main() -> Result<(), Box<dyn std::error::Error>> {
    println!("cargo:rerun-if-changed=../../addons/daemon/api/proto/src/main/proto/hub.proto");
    println!("cargo:rerun-if-changed=../../addons/daemon/api/proto/src/main/proto/agent.proto");
    prost_build::compile_protos(
        &[
            "../../addons/daemon/api/proto/src/main/proto/hub.proto",
            "../../addons/daemon/api/proto/src/main/proto/agent.proto",
        ],
        &["../../addons/daemon/api/proto/src/main/proto"],
    )?;
    Ok(())
}
