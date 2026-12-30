use std::io::{self, Write};

#[tokio::main(flavor = "current_thread")]
async fn main() {
    match termux_utils::clipboard_get().await {
        Ok(text) => {
            let mut out = io::stdout().lock();
            if let Err(error) = out
                .write_all(text.as_bytes())
                .and_then(|_| out.write_all(b"\n"))
                .and_then(|_| out.flush())
            {
                eprintln!("termux-clipboard-get: {error}");
                std::process::exit(1);
            }
        }
        Err(error) => {
            eprintln!("termux-clipboard-get: {error}");
            std::process::exit(2);
        }
    }
}
