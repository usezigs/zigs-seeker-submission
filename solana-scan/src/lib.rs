//! Native Privacy Rings scan adapter for Android.

use std::{
    collections::{BTreeMap, HashMap},
    ffi::{c_char, CStr, CString},
    sync::{
        atomic::{AtomicU64, Ordering},
        LazyLock, Mutex,
    },
};

use serde::Deserialize;
use serde_json::{json, Value};

mod payment;
mod scan;
mod wire;

use payment::{Assembled, Prepared, SpendRequest};
use scan::{registry_address, tree_fee, Account, Scan, ScanResult};
use wire::Result;

const INPUT: &str = "The private Solana scan input could not be read.";
const CLOSED: &str = "The private Solana scan has ended.";
static NEXT: AtomicU64 = AtomicU64::new(1);
enum Job {
    Scan(Box<Scan>),
    Prepared(Box<Prepared>),
    Assembled(Box<Assembled>),
}

static JOBS: LazyLock<Mutex<HashMap<u64, Job>>> = LazyLock::new(|| Mutex::new(HashMap::new()));

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Start {
    tip: u64,
    label: String,
    seed: String,
    group: String,
    address: String,
    asset_registry: Option<Account>,
    #[serde(default)]
    deposits: BTreeMap<String, u64>,
    #[serde(default)]
    input_ids: Vec<String>,
    #[serde(default)]
    historical_inputs: bool,
    draft: Option<SpendRequest>,
}

fn dispatch(method: &str, input: &str) -> Result<Value> {
    match method {
        "registry" => {
            let label: String = serde_json::from_str(input).map_err(|_| INPUT)?;
            Ok(json!(registry_address(&label)?))
        }
        "treeFee" => {
            let account: Account = serde_json::from_str(input).map_err(|_| INPUT)?;
            Ok(json!(tree_fee(account)?.to_string()))
        }
        "begin" => {
            let values: Start = serde_json::from_str(input).map_err(|_| INPUT)?;
            let mut scan = Scan::new(
                values.tip,
                &values.label,
                &values.seed,
                &values.group,
                &values.address,
                values.asset_registry,
            )?;
            scan.expect_deposits(values.deposits)?;
            if values.historical_inputs && (values.input_ids.is_empty() || values.draft.is_some()) {
                return Err(INPUT);
            }
            scan.expect_inputs(values.input_ids, values.historical_inputs)?;
            scan.draft(values.draft);
            let id = NEXT.fetch_add(1, Ordering::Relaxed);
            let request = scan.request();
            let mut active = JOBS.lock().map_err(|_| CLOSED)?;
            if active.len() >= 4 {
                return Err("Too many private Solana scans are running.");
            }
            active.insert(id, Job::Scan(Box::new(scan)));
            Ok(json!({ "id": id, "request": request }))
        }
        "page" => {
            let (id, page): (u64, String) = serde_json::from_str(input).map_err(|_| INPUT)?;
            let mut active = JOBS.lock().map_err(|_| CLOSED)?;
            let Job::Scan(mut scan) = active.remove(&id).ok_or(CLOSED)? else {
                return Err(CLOSED);
            };
            match scan.advance(&page)? {
                Some(ScanResult::Balance(balance)) => Ok(json!({ "balance": balance })),
                Some(ScanResult::Payment(payment)) => {
                    let requests = payment.requests();
                    active.insert(id, Job::Prepared(payment));
                    Ok(json!({ "proofReads": requests }))
                }
                None => {
                    let request = scan.request();
                    active.insert(id, Job::Scan(scan));
                    Ok(json!({ "request": request }))
                }
            }
        }
        "witness" => {
            let (id, inclusion, exclusion): (u64, Value, Value) =
                serde_json::from_str(input).map_err(|_| INPUT)?;
            let mut active = JOBS.lock().map_err(|_| CLOSED)?;
            let Job::Prepared(payment) = active.remove(&id).ok_or(CLOSED)? else {
                return Err(CLOSED);
            };
            let (assembled, request) = payment.witness(inclusion, exclusion)?;
            active.insert(id, Job::Assembled(Box::new(assembled)));
            Ok(json!({ "request": request }))
        }
        "finishPayment" => {
            let (id, proof): (u64, Value) = serde_json::from_str(input).map_err(|_| INPUT)?;
            let state = JOBS.lock().map_err(|_| CLOSED)?.remove(&id).ok_or(CLOSED)?;
            let Job::Assembled(assembled) = state else {
                return Err(CLOSED);
            };
            assembled.finish(proof)
        }
        "close" => {
            let id: u64 = serde_json::from_str(input).map_err(|_| INPUT)?;
            JOBS.lock().map_err(|_| CLOSED)?.remove(&id);
            Ok(Value::Null)
        }
        _ => Err(INPUT),
    }
}

/// # Safety
/// Both pointers must reference readable NUL-terminated strings for this call.
#[no_mangle]
pub unsafe extern "C" fn zigs_sol_scan_call(
    method: *const c_char,
    input: *const c_char,
) -> *mut c_char {
    let response = (|| {
        if method.is_null() || input.is_null() {
            return Err(INPUT);
        }
        let method = unsafe { CStr::from_ptr(method) }
            .to_str()
            .map_err(|_| INPUT)?;
        let input = unsafe { CStr::from_ptr(input) }
            .to_str()
            .map_err(|_| INPUT)?;
        dispatch(method, input)
    })();
    let value = match response {
        Ok(value) => json!({ "ok": value }),
        Err(reason) => json!({ "err": reason }),
    };
    CString::new(value.to_string())
        .expect("JSON escapes NUL")
        .into_raw()
}

/// # Safety
/// The pointer must be null or a result from zigs_sol_scan_call that has not been freed.
#[no_mangle]
pub unsafe extern "C" fn zigs_sol_scan_free(result: *mut c_char) {
    if !result.is_null() {
        drop(unsafe { CString::from_raw(result) });
    }
}
