//! Synthetic indexer records for the Android and web balance comparison.
use std::io::{self, Read};

use base64::prelude::{Engine, BASE64_STANDARD};
use serde_json::{json, Value};
use spr_interface::{pda::spl_asset_registry, state::SplAssetRegistry};
use spr_keypair::{hash::poseidon, NullifierKey, ShieldedAddress, ViewingKey};
use spr_transaction::{
    serialization::{
        confidential::{Confidential, ConfidentialEncode},
        proofless::{Proofless, ProoflessEncode},
    },
    Address, AssetRegistry, Data, Mint, OwnerCx, Utxo, UtxoSerialization,
};
use wasm_sol_engine::{codec::unhex_array, consts::POOL_DEVNET, frost, roles};

const TREE: u16 = 0;
const USDC_ID: u64 = 7;

struct Holder {
    address: ShieldedAddress,
    nullifier: NullifierKey,
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let mut buffer = String::new();
    io::stdin().read_to_string(&mut buffer)?;
    let input: Value = serde_json::from_str(&buffer)?;
    let seed = unhex_array(input["seed"].as_str().ok_or("seed")?, "synthetic seed")?;
    let group = unhex_array(input["group"].as_str().ok_or("group")?, "synthetic group")?;
    let row = frost::check_cluster(input["label"].as_str().ok_or("label")?)?;
    let legacy = roles::derive(&seed, &group)?;
    let private = roles::derive_pda(row, &seed, &group)?;
    let holders = (
        holder(&private.address, private.nullifier_secret)?,
        holder(&legacy.address, legacy.nullifier_secret)?,
    );
    let usdc = Address::new_from_array(row.usdc_mint());
    let registry = AssetRegistry::new([(USDC_ID, usdc)])?;
    let (main_deposit, main_nullifier) =
        deposit(&holders.0, Mint::SOL, 1_250_000_000, 30, &registry)?;
    let main_hash = main_deposit["outputs"][0]["outputSlot"]["outputContext"]["hash"]
        .as_str()
        .ok_or("state commitment")?;
    let proofs = proof_responses(main_hash, &main_nullifier)?;
    let (token, _) = deposit(
        &holders.0,
        Mint::new(usdc, USDC_ID),
        3_750_000,
        31,
        &registry,
    )?;
    let (legacy_note, _) = deposit(&holders.1, Mint::SOL, 125_000_000, 32, &registry)?;
    let (mut altered, _) = deposit(&holders.0, Mint::SOL, 95_000_000_000, 33, &registry)?;
    altered["outputs"][0]["outputSlot"]["outputContext"]["hash"] = json!(base58([42; 32]));
    let (incoming, _) = confidential(&holders.0, 250_000_000, 34, &registry, &[])?;
    let (change, change_nullifier) =
        confidential(&holders.0, 400_000_000, 35, &registry, &[main_nullifier])?;
    let spend = event(36, None, None, vec![], &[change_nullifier]);
    let mut deposits = vec![main_deposit, token, legacy_note, altered];
    if let Some(extra) = input["extra"].as_array() {
        for item in extra {
            let slot = u8::try_from(item["slot"].as_u64().ok_or("deposit slot")?)?;
            let amount = item["amount"].as_u64().ok_or("deposit amount")?;
            let signature = item["signature"].as_str().ok_or("deposit signature")?;
            let (mut output, _) = deposit(&holders.0, Mint::SOL, amount, slot, &registry)?;
            output["signature"] = json!(signature);
            output["outputs"][0]["txSignature"] = json!(signature);
            deposits.push(output);
        }
    }
    println!(
        "{}",
        json!({
            "registry": spl_asset_registry(&usdc).to_string(),
            "mint": usdc.to_string(),
            "account": { "owner": base58(POOL_DEVNET), "executable": false,
                "data": [BASE64_STANDARD.encode(SplAssetRegistry::account_bytes(usdc, USDC_ID)), "base64"] },
            "deposits": deposits,
            "transactions": [incoming],
            "spends": [change, spend],
            "proofs": proofs,
        })
    );
    Ok(())
}

// Make a valid synthetic membership proof for the funding note. The public prover fixture's
// empty indexed tree covers every nonzero nullifier below its sentinel.
fn proof_responses(hash: &str, nullifier: &str) -> Result<Value, Box<dyn std::error::Error>> {
    let fixture: Value =
        serde_json::from_str(include_str!("../../../web/sol/prover/selftest-1x2.json"))?;
    let sample = &fixture["inputs"][0];
    let mut root: [u8; 32] = bs58::decode(hash)
        .into_vec()?
        .try_into()
        .map_err(|_| "commitment size")?;
    let bytes = |value: &Value| -> Result<[u8; 32], Box<dyn std::error::Error>> {
        let hex = value
            .as_str()
            .and_then(|text| text.strip_prefix("0x"))
            .ok_or("proof fixture field")?;
        Ok(unhex_array(hex, "proof fixture field")?)
    };
    let mut state_path = Vec::new();
    for (level, sibling) in sample["statePathElements"]
        .as_array()
        .ok_or("state path")?
        .iter()
        .enumerate()
    {
        let sibling = bytes(sibling)?;
        root = if (30u64 >> level) & 1 == 0 {
            poseidon(&[&root, &sibling])?
        } else {
            poseidon(&[&sibling, &root])?
        };
        state_path.push(base58(sibling));
    }
    let exclusion_path = sample["nullifierLowPathElements"]
        .as_array()
        .ok_or("exclusion path")?
        .iter()
        .map(|value| bytes(value).map(base58))
        .collect::<Result<Vec<_>, _>>()?;
    let tree = spr_interface::pda::tree(TREE).to_string();
    Ok(json!({
        "state": { "leaf": hash, "leafIndex": 30, "path": state_path, "root": base58(root),
            "rootSeq": 36, "rootIndex": 0, "merkleContext": { "tree": tree, "treeType": 1 } },
        "exclusion": { "leaf": nullifier, "lowElementIndex": 0, "highElementIndex": 1,
            "lowElement": base58(bytes(&sample["nullifierLowValue"])?),
            "highElement": base58(bytes(&sample["nullifierNextValue"])?), "path": exclusion_path,
            "root": base58(bytes(&fixture["treeSlots"][0]["nullifierRoot"])?),
            "rootSeq": 1, "rootIndex": 0, "merkleContext": { "tree": tree, "treeType": 2 } },
    }))
}

fn holder(bytes: &[u8], secret: [u8; 31]) -> Result<Holder, Box<dyn std::error::Error>> {
    Ok(Holder {
        address: ShieldedAddress::from_bytes(bytes.try_into()?)?,
        nullifier: NullifierKey::from_secret(secret),
    })
}

fn base58(bytes: impl AsRef<[u8]>) -> String {
    bs58::encode(bytes).into_string()
}

fn note(owner: &Holder, asset: Mint, amount: u64, nonce: u8) -> Utxo {
    Utxo {
        owner: owner.address.signing_pubkey,
        asset,
        amount,
        blinding: [nonce; 32],
        ring_program_id: None,
        data: Data::default(),
    }
}

fn context<'a>(holder: &Holder, assets: &'a AssetRegistry) -> OwnerCx<'a> {
    OwnerCx {
        owner: holder.address.signing_pubkey,
        assets,
        ring_program_id: None,
        first_nullifier: None,
    }
}

fn output(
    owner: &Holder,
    nonce: u8,
    utxo: &Utxo,
    view_tag: [u8; 32],
    payload: Vec<u8>,
) -> Result<(Value, String), Box<dyn std::error::Error>> {
    let hash = utxo.hash(&owner.address.nullifier_pubkey, &[0; 32], &[0; 32], TREE)?;
    let nullifier = owner.nullifier.nullifier(&hash, &utxo.blinding)?;
    Ok((
        json!({ "viewTag": base58(view_tag), "payload": BASE64_STANDARD.encode(payload),
        "outputContext": { "hash": base58(hash), "treeId": TREE, "leafIndex": nonce,
            "tree": spr_interface::pda::tree(TREE).to_string() } }),
        base58(nullifier),
    ))
}

fn deposit(
    owner: &Holder,
    asset: Mint,
    amount: u64,
    nonce: u8,
    assets: &AssetRegistry,
) -> Result<(Value, String), Box<dyn std::error::Error>> {
    let utxo = note(owner, asset, amount, nonce);
    let tag = owner.address.signing_pubkey.confidential_view_tag()?;
    let encoded = Proofless::encode(
        std::slice::from_ref(&utxo),
        &context(owner, assets),
        tag,
        &ProoflessEncode {
            owner_hash: owner.address.owner_hash()?,
            data_hash: None,
            ring_data_hash: None,
        },
    )?;
    let (output, nullifier) = output(owner, nonce, &utxo, tag, encoded.data)?;
    let signature = base58([nonce; 64]);
    Ok((
        json!({ "slot": nonce, "signature": signature, "outputs": [{
        "slot": nonce, "txSignature": signature, "outputSlot": output,
    }] }),
        nullifier,
    ))
}

fn confidential(
    owner: &Holder,
    amount: u64,
    nonce: u8,
    assets: &AssetRegistry,
    spent: &[String],
) -> Result<(Value, String), Box<dyn std::error::Error>> {
    let utxo = note(owner, Mint::SOL, amount, nonce);
    let tag = owner.address.signing_pubkey.confidential_view_tag()?;
    let tx = ViewingKey::from_bytes(&[nonce; 32]);
    let public = BASE64_STANDARD.encode(tx.pubkey().as_bytes());
    let salt = [nonce; 16];
    let encoded = Confidential::encode(
        std::slice::from_ref(&utxo),
        &context(owner, assets),
        tag,
        &ConfidentialEncode {
            tx,
            recipient_pubkey: owner.address.viewing_pubkey,
            salt,
            slot_index: 0,
        },
    )?;
    let (output, nullifier) = output(owner, nonce, &utxo, tag, encoded.data)?;
    Ok((
        event(
            nonce,
            Some(public),
            Some(BASE64_STANDARD.encode(salt)),
            vec![output],
            spent,
        ),
        nullifier,
    ))
}

fn event(
    nonce: u8,
    public: Option<String>,
    salt: Option<String>,
    outputs: Vec<Value>,
    spent: &[String],
) -> Value {
    let signature = base58([nonce; 64]);
    json!({ "slot": nonce, "signature": signature, "events": [{
        "slot": nonce, "txSignature": signature, "eventIndex": 0, "txViewingPk": public, "salt": salt,
        "outputSlots": outputs, "messages": [], "nullifiers": spent, "proofless": false,
    }] })
}
