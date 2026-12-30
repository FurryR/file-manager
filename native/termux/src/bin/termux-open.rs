use std::io;

#[tokio::main(flavor = "current_thread")]
async fn main() {
    if let Err(error) = run().await {
        eprintln!("termux-open: {error}");
        std::process::exit(2);
    }
}

async fn run() -> io::Result<()> {
    let mut args = std::env::args().skip(1);
    let mut target: Option<String> = None;
    while let Some(arg) = args.next() {
        match arg.as_str() {
            "--" => {
                target = args.next();
                break;
            }
            "--content-type" | "-t" => {
                let _ = args.next();
            }
            value if value.starts_with('-') => {}
            _ => {
                target = Some(arg);
                break;
            }
        }
    }
    let target = target.ok_or_else(|| io::Error::other("Usage: termux-open [--] PATH_OR_URL"))?;
    if termux_utils::is_url(&target) {
        return termux_utils::open_target(target, false).await;
    }
    let (path, directory) = termux_utils::resolve_path(&target)?;
    termux_utils::open_target(path, directory).await
}
