//! An unfunded proposal for the mixed Android/web signing test. The proof and RPC are fixtures.
extern crate wasm_sol_engine as p3_check;

use std::io::{self, Read};

use base64::prelude::{Engine, BASE64_STANDARD};
use p3_check::{
    approve::Device,
    bytes::hex,
    codec::unhex_array,
    consts::Key,
    frost,
    hashes::{Utxo, TREE_ID},
    intent::{Intent, Pay, Payee, Program, Spend},
    pay::{approve_pay, Read as PaymentRead},
    pins::Pins,
    plain_display::base58,
    program::{proposal_address, KIND_PROPOSAL},
    roles,
};
use serde_json::{json, Value};

#[path = "../../../wasm-sol/tests/common/fixture.rs"]
mod fixture;

mod common {
    use p3_check::consts::Key;
    pub const NONCE: Key = [9; 32];
    pub const PAYER: Key = [0x42; 32];
    pub const EXPIRY: u64 = 1_800_000_000;
    pub const NOW: u64 = EXPIRY - 3_600;

    pub fn field(n: u64) -> Key {
        let mut out = [0; 32];
        out[24..].copy_from_slice(&n.to_be_bytes());
        out
    }
}

pub use common::PAYER;
use common::{field, EXPIRY, NONCE, NOW};
use fixture::{payee, plan_slots, Fixture, Spec, Wallet, SOL};

fn with_spend(intent: &Intent, update: impl FnOnce(&mut Spend)) -> Intent {
    let mut intent = intent.clone();
    match &mut intent {
        Intent::Transfer { spend, .. } | Intent::Withdrawal { spend, .. } => update(spend),
        _ => panic!("Fixture needs a spend"),
    }
    intent
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let mut buffer = String::new();
    io::stdin().read_to_string(&mut buffer)?;
    let input: Value = serde_json::from_str(&buffer)?;
    let lookup = |key| input[key].as_str().ok_or("Missing fixture field");
    let row = frost::check_cluster(lookup("label")?)?;
    let seed = unhex_array(lookup("seed")?, "synthetic seed")?;
    let group: Key = unhex_array(lookup("group")?, "synthetic group")?;
    let payer = unhex_array(lookup("payer")?, "synthetic payer")?;
    let now = input["now"].as_u64().ok_or("now")?;
    let expiry = now + 900;
    let legacy = roles::derive(&seed, &group)?;
    let own = roles::derive_pda(row, &seed, &group)?;
    let wallet = Wallet {
        signer: own.pda,
        nullifier_secret: own.nullifier_secret,
        viewing_sk: legacy.viewing_sk,
        tag: 2,
    };
    let spec = Spec {
        inputs: vec![(SOL, 1_250_000_000)],
        pay: Some((SOL, 200_000_000)),
        ..Spec::transfer()
    };
    let mut fixture = Fixture::build_on(row, &spec, group, wallet, payee());
    fixture.pins = Pins::devnet(
        group,
        legacy.nullifier_pk,
        legacy.viewing_pk,
        payer,
        own.nullifier_pk,
    )?
    .on_deployment(row, row.genesis)?
    .for_pda()?;
    let note = &mut fixture.snapshot.inputs[0];
    note.blinding = [30; 32];
    let utxo = Utxo {
        owner_hash: own.owner_hash,
        mint: SOL,
        amount: note.amount,
        blinding: note.blinding,
    };
    let hash = utxo.hash(TREE_ID)?;
    let nullifier = utxo.nullifier(TREE_ID, &own.nullifier_secret)?;
    fixture.tx.inputs[0].nullifier = nullifier;
    fixture.tx.tx_viewing_pk = fixture.tx_key().public();
    fixture.tx.expiry = expiry;
    fixture.plan.outputs = plan_slots(&spec, &nullifier);
    fixture.resync();
    fixture.reprove();
    let pay = Pay {
        expiry,
        inputs: 1,
        outputs: fixture.tx.outputs.len().try_into()?,
        payee: Payee::Shielded(fixture.payee.address()),
        mint: SOL,
        amount: 200_000_000,
    };
    fixture.intent = Intent::Program(Program::Approve { pay: pay.clone() });
    let proposal = fixture.proposal();
    fixture.snapshot.fee_per_tree = 1_200;
    let device = Device {
        pins: &fixture.pins,
        snapshot: &fixture.snapshot,
        now,
    };
    let payment = approve_pay(
        (&pay, &proposal.plan, &proposal.transact),
        &device,
        None,
        PaymentRead::Device(None),
    )
    .map_err(|why| format!("Fixture failed: {:?}", why.violations))?;
    let (address, bump) = proposal_address(row, &group, &payment.commitment, &payment.body)?;
    let account = [&[KIND_PROPOSAL, bump][..], &payment.body].concat();
    println!(
        "{}",
        json!({
            "fields": {
                "intent": hex(&proposal.intent.encode()), "plan": hex(&proposal.plan.encode()?),
                "inputIds": [hex(&hash)], "salt": hex(&fixture.tx.salt), "expiry": expiry.to_string(),
                "transact": hex(&proposal.transact), "account": hex(&address), "body": hex(&payment.body),
                "createTx": base58(&[7; 64]), "createdAt": now * 1000,
            },
            "key": base58(&address),
            "tree": base58(&fixture.pins.input_tree),
            "owner": base58(&fixture.pins.program),
            "pool": base58(&fixture.pins.pool),
            "data": BASE64_STANDARD.encode(account),
            "fee": 1200,
        })
    );
    Ok(())
}
