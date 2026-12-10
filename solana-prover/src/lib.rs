//! Native bridge to the pinned Privacy Rings prover. Requests remain in process.
use std::{
    ffi::{CStr, CString, c_char},
    fs::File,
    io::Read,
    path::Path,
    sync::Mutex,
};

use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use zopro_spr::{Circuit, Prover};

const CATALOG: &str = include_str!("../keys.json");
const MAX_REQUEST: usize = 512 * 1_024;
const BAD_REQUEST: &str = "The private Solana proving request is not supported.";
const BAD_KEY: &str = "The private Solana proving key could not be verified.";
const BAD_PROOF: &str = "This device could not make a verified private Solana proof.";
static PROVING: Mutex<()> = Mutex::new(());

/// The pinned public key path, size and digest for a supported confidential transfer.
pub fn key_info(inputs: u64) -> Result<Value, &'static str> {
    let catalog: Value = serde_json::from_str(CATALOG).map_err(|_| BAD_KEY)?;
    let entry = catalog["records"]
        .get(inputs.to_string())
        .ok_or(BAD_REQUEST)?;
    let base = catalog["base"].as_str().ok_or(BAD_KEY)?;
    let file = entry["file"].as_str().ok_or(BAD_KEY)?;
    Ok(json!({
        "name": entry["name"],
        "file": file,
        "url": format!("{base}{file}"),
        "size": entry["size"],
        "sha256": entry["sha256"],
        "keySha256": entry["keySha256"],
    }))
}

pub fn request_inputs(request: &str) -> Result<u64, &'static str> {
    if request.len() > MAX_REQUEST {
        return Err(BAD_REQUEST);
    }
    let body: Value = serde_json::from_str(request).map_err(|_| BAD_REQUEST)?;
    if body["circuitType"].as_str() != Some("transfer-confidential")
        || body["nOutputs"].as_u64() != Some(2)
    {
        return Err(BAD_REQUEST);
    }
    let inputs = body["nInputs"].as_u64().ok_or(BAD_REQUEST)?;
    if body["inputs"].as_array().map(|list| list.len() as u64) != Some(inputs)
        || body["outputs"].as_array().map(Vec::len) != Some(2)
    {
        return Err(BAD_REQUEST);
    }
    key_info(inputs)?;
    Ok(inputs)
}

fn read_key(path: &Path, info: &Value) -> Result<Vec<u8>, &'static str> {
    let size = info["size"].as_u64().ok_or(BAD_KEY)?;
    let file = File::open(path).map_err(|_| BAD_KEY)?;
    let metadata = file.metadata().map_err(|_| BAD_KEY)?;
    if !metadata.is_file() || metadata.len() != size {
        return Err(BAD_KEY);
    }
    let mut bytes = Vec::with_capacity(size as usize);
    file.take(size + 1)
        .read_to_end(&mut bytes)
        .map_err(|_| BAD_KEY)?;
    let hash = format!("{:x}", Sha256::digest(&bytes));
    if bytes.len() as u64 != size || Some(hash.as_str()) != info["sha256"].as_str() {
        return Err(BAD_KEY);
    }
    Ok(bytes)
}

/// Proves the exact request with a pinned key and returns only the verified public proof.
pub fn prove(request: &str, path: &Path) -> Result<Value, &'static str> {
    let inputs = request_inputs(request)?;
    let key = key_info(inputs)?;
    let _job = PROVING
        .try_lock()
        .map_err(|_| "Another private Solana proof is running.")?;
    let mut prover = {
        let bytes = read_key(path, &key)?;
        Prover::load(&bytes).map_err(|_| BAD_KEY)?
    };
    if prover.circuit() != Circuit::TransferConfidential
        || prover.shape() != (inputs as u32, 2)
        || Some(prover.name()) != key["name"].as_str()
        || Some(prover.key_sha256()) != key["keySha256"].as_str()
    {
        return Err(BAD_KEY);
    }
    // Upstream verifies the proof against the witness of this request before returning.
    let result = prover.prove(request).map_err(|_| BAD_PROOF)?;
    Ok(result.proof_json)
}

fn invoke(method: &str, input: &str) -> Result<Value, &'static str> {
    match method {
        "key" => key_info(request_inputs(input)?),
        "prove" => {
            if input.len() > MAX_REQUEST * 2 + 4_096 {
                return Err(BAD_REQUEST);
            }
            let (request, path): (String, String) =
                serde_json::from_str(input).map_err(|_| BAD_REQUEST)?;
            prove(&request, Path::new(&path))
        }
        _ => Err(BAD_REQUEST),
    }
}

/// # Safety
/// Both pointers must reference readable NUL-terminated strings for this call.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn zigs_sol_prover_call(
    method: *const c_char,
    input: *const c_char,
) -> *mut c_char {
    let result = (|| {
        if method.is_null() || input.is_null() {
            return Err(BAD_REQUEST);
        }
        let method = unsafe { CStr::from_ptr(method) }
            .to_str()
            .map_err(|_| BAD_REQUEST)?;
        let input = unsafe { CStr::from_ptr(input) }
            .to_str()
            .map_err(|_| BAD_REQUEST)?;
        invoke(method, input)
    })();
    let value = match result {
        Ok(value) => json!({ "ok": value }),
        Err(reason) => json!({ "err": reason }),
    };
    CString::new(value.to_string())
        .expect("JSON escapes NUL")
        .into_raw()
}

/// # Safety
/// The pointer must be null or a result from zigs_sol_prover_call that has not been freed.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn zigs_sol_prover_free(result: *mut c_char) {
    if !result.is_null() {
        drop(unsafe { CString::from_raw(result) });
    }
}
