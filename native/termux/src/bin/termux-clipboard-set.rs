use std::io::{self, Read};

#[tokio::main(flavor = "current_thread")]
async fn main() {
    if let Err(error) = run().await {
        eprintln!("termux-clipboard-set: {error}");
        std::process::exit(2);
    }
}

async fn run() -> io::Result<()> {
    let mut args: Vec<String> = std::env::args().skip(1).collect();
    if args.first().is_some_and(|arg| arg == "--") {
        args.remove(0);
    }
    let text = if args.is_empty() {
        let mut buffer = String::new();
        io::stdin().read_to_string(&mut buffer)?;
        buffer.trim_end_matches(['\r', '\n']).to_owned()
    } else {
        args.join(" ")
    };
    termux_utils::clipboard_set(text).await
}
