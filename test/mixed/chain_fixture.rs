use std::io::{self, Read};

use base64::{engine::general_purpose::STANDARD as B64, Engine};
use incrementalmerkletree::frontier::CommitmentTree;
use orchard::{keys::FullViewingKey, note::ExtractedNoteCommitment, tree::MerkleHashOrchard};
use prost::Message;
use serde_json::{json, Value};
use zcash_client_backend::proto::{
    compact_formats::{CompactBlock, CompactTx, CompactTxIn, TxOut}, service::TreeState,
};
use zcash_primitives::{merkle_tree::write_commitment_tree, transaction::Transaction};
use zcash_protocol::consensus::BranchId;

#[allow(dead_code)]
#[path = "../src/testchain.rs"]
mod testchain;

mod memo {
    use super::*;
    pub(crate) fn commitment_bytes(note: &orchard::Note) -> [u8; 32] {
        ExtractedNoteCommitment::from(note.commitment()).to_bytes()
    }
}

fn main() {
    let mut raw = String::new();
    io::stdin().read_to_string(&mut raw).unwrap();
    let input: Value = serde_json::from_str(&raw).unwrap();
    let start = if input["network"] == "mainnet" { 3_550_000 } else { 4_500_000 };
    let mut chain = testchain::Chain::new(start);
    let mut txid = None;
    let mut transparent_inputs = 0;
    let mut prevouts = vec![];
    let mut public_outputs = vec![];
    let mut mined_height = None;
    let mut tree_height = start - 1;
    match input["op"].as_str().unwrap() {
        "start" => chain.grow(1, 0),
        "fund" => {
            chain.grow(1, 0);
            let fvk: [u8; 96] = hex::decode(input["fvk"].as_str().unwrap()).unwrap().try_into().unwrap();
            let key = FullViewingKey::from_bytes(&fvk).unwrap();
            let (tx, _) = testchain::pays(testchain::external(&key), 1_000_000, testchain::no_memo(), None);
            chain.push(vec![tx], 0);
            chain.grow(2, 0);
        }
        "submit" | "tree" | "swap-payout" | "advance" | "grow" | "deadline" => {
            chain.blocks = input["blocks"].as_array().unwrap().iter().map(|block| {
                let wire = B64.decode(block.as_str().unwrap()).unwrap();
                CompactBlock::decode(wire.as_slice()).unwrap()
            }).collect();
            if input["op"] == "tree" {
                tree_height = input["height"].as_u64().unwrap() as u32;
            } else if input["op"] == "grow" {
                let blocks = input["count"].as_u64().unwrap() as usize;
                assert!(blocks <= 10);
                chain.grow(blocks, 0);
            } else if input["op"] == "advance" || input["op"] == "deadline" {
                let target = input["height"].as_u64().unwrap() as u32;
                let gap = target.checked_sub(chain.last_height()).unwrap();
                assert!(gap <= 4_000);
                chain.grow(gap as usize, 0);
                if input["op"] == "advance" {
                    let fvk: [u8; 96] = hex::decode(input["fvk"].as_str().unwrap()).unwrap().try_into().unwrap();
                    let key = FullViewingKey::from_bytes(&fvk).unwrap();
                    let (tx, _) = testchain::pays(testchain::external(&key), 1_500_000, testchain::no_memo(), None);
                    chain.push(vec![tx], 0);
                    chain.grow(2, 0);
                }
            } else if input["op"] == "swap-payout" {
                assert_eq!(input["network"], "mainnet");
                let fvk: [u8; 96] = hex::decode(input["fvk"].as_str().unwrap()).unwrap().try_into().unwrap();
                let key = FullViewingKey::from_bytes(&fvk).unwrap();
                let (tx, _) = testchain::pays(testchain::external(&key), 132_000_000, testchain::no_memo(), None);
                txid = Some(hex::encode(tx.txid.iter().rev().copied().collect::<Vec<_>>()));
                chain.push(vec![tx], 0);
                chain.grow(2, 0);
            } else {
                let wire = hex::decode(input["tx"].as_str().unwrap()).unwrap();
                let tx = Transaction::read(wire.as_slice(), BranchId::Nu7).unwrap();
                txid = Some(tx.txid().to_string());
                transparent_inputs = tx.transparent_bundle().map_or(0, |bundle| bundle.vin.len());
                let mut compact = if tx.ironwood_bundle().is_some() {
                    testchain::compact_of(&tx)
                } else {
                    CompactTx { txid: <[u8; 32]>::from(tx.txid()).to_vec(), ..Default::default() }
                };
                if let Some(bundle) = tx.transparent_bundle() {
                    for input in &bundle.vin {
                        let hash = input.prevout().hash();
                        let index = input.prevout().n();
                        prevouts.push(json!({"hash": hex::encode(hash), "index": index}));
                        compact.vin.push(CompactTxIn { prevout_txid: hash.to_vec(), prevout_index: index });
                    }
                    for output in &bundle.vout {
                        let script = output.script_pubkey().0.0.clone();
                        let value = output.value().into_u64();
                        public_outputs.push(json!({"script": hex::encode(&script), "value": value}));
                        compact.vout.push(TxOut { script_pub_key: script, value });
                    }
                }
                chain.push(vec![compact], 0);
                mined_height = Some(chain.last_height());
                chain.grow(2, 0);
            }
        }
        _ => panic!("unknown operation"),
    };
    let mut frontier = CommitmentTree::<MerkleHashOrchard, 32>::empty();
    for block in chain.blocks.iter().take_while(|block| block.height <= u64::from(tree_height)) {
        for action in block.vtx.iter().flat_map(|tx| &tx.ironwood_actions) {
            let raw: [u8; 32] = action.cmx.as_slice().try_into().unwrap();
            let leaf = Option::<MerkleHashOrchard>::from(MerkleHashOrchard::from_bytes(&raw)).unwrap();
            frontier.append(leaf).unwrap();
        }
    }
    let mut serialized = vec![];
    write_commitment_tree(&frontier, &mut serialized).unwrap();
    let hash = chain.at(tree_height).map_or_else(|| "00".repeat(32), |block| {
        hex::encode(block.hash.iter().rev().copied().collect::<Vec<_>>())
    });
    let tree = TreeState { height: u64::from(tree_height), hash, ironwood_tree: hex::encode(serialized),
        ..Default::default() };
    let blocks: Vec<_> = chain.blocks.iter().map(|b| B64.encode(b.encode_to_vec())).collect();
    println!("{}", json!({"start": start, "tree": B64.encode(tree.encode_to_vec()), "blocks": blocks,
        "txid": txid, "transparentInputs": transparent_inputs, "prevouts": prevouts, "publicOutputs": public_outputs,
        "minedHeight": mined_height}));
}
