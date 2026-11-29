fn main() -> Result<(), Box<dyn std::error::Error>> {
    println!("cargo:rerun-if-changed=../../proto/src/main/proto/hub.proto");
    println!("cargo:rerun-if-changed=../../proto/src/main/proto/agent.proto");
    prost_build::compile_protos(
        &[
            "../../proto/src/main/proto/hub.proto",
            "../../proto/src/main/proto/agent.proto",
        ],
        &["../../proto/src/main/proto"],
    )?;
    Ok(())
}
