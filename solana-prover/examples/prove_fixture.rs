//! Produce a proof for the public startup fixture used by the web and Android apps.
use std::path::PathBuf;

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let path = std::env::args_os()
        .nth(1)
        .map(PathBuf::from)
        .ok_or("Pass the pinned 1x2 key path.")?;
    let request = include_str!("../../../web/sol/prover/selftest-1x2.json");
    println!("{}", zigs_solana_prover::prove(request, &path)?);
    Ok(())
}
