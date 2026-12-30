use std::io;

#[tokio::main(flavor = "current_thread")]
async fn main() {
    if let Err(error) = run().await {
        eprintln!("termux-open-url: {error}");
        std::process::exit(2);
    }
}

async fn run() -> io::Result<()> {
    let raw = std::env::args().nth(1)
        .ok_or_else(|| io::Error::other("Usage: termux-open-url URL"))?;
    let url = termux_utils::normalize_url(&raw);
    if !termux_utils::is_url(&url) {
        return Err(io::Error::other("only http(s) URLs can be opened"));
    }
    termux_utils::open_target(url, false).await
}
