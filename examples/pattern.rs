// Integration fixture: only accepts an ephemeral invitation over stdin.
#[path = "../src/lan.rs"]
mod lan;
use std::{sync::atomic::Ordering::SeqCst, thread, time::Duration};
fn main() {
    let mut ticket = String::new();
    std::io::stdin().read_line(&mut ticket).unwrap();
    let scratch = std::env::args().nth(1).unwrap();
    let sender = lan::Hub::new(scratch.into(), true);
    assert!(sender.scan(ticket.trim()));
    let mut bytes = vec![131, 0, 0, 0];
    bytes.extend(std::fs::read("out/pattern.jpg").unwrap());
    for _ in 0..250 {
        if sender.live.load(SeqCst) {
            sender.put(bytes.clone());
        }
        thread::sleep(Duration::from_millis(40));
    }
    sender.stop();
    sender.forget();
}
