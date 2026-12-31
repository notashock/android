//! Runs the tunnel for a given warp.json and server address without asking Cloudflare: for tests/peer (see there).
fn main() {
    let a: Vec<String> = std::env::args().collect();
    let acc = warp::account::Account::load(std::path::Path::new(&a[1])).expect("account");
    let t = warp::tunnel::start(&acc).expect("tunnel");
    t.endpoint(acc.endpoint.parse().expect("endpoint"));
    warp::say(&format!("READY {}", t.port));
    warp::say(&t.wait());
}
