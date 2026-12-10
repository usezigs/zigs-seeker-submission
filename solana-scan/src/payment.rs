//! Build the same confidential transfer and proposal wire used by the web wallet.
use std::{cmp::Reverse, collections::HashSet, sync::Mutex};

use serde::Deserialize;
use serde_json::{json, Value};
use spr_client::{
    assemble_with_dummy_policy, AssembledTransfer, ClientError, MerkleContext, MerkleProof,
    NonInclusionProof, Proof, ProveRequest, Prover, SpendProof,
};
use spr_indexer_api::{GetMerkleProofsResponse, GetNonInclusionProofsResponse};
use spr_interface::instruction::instruction_data::transact::{OwnerTag, TransactIxData};
use spr_keypair::{NullifierKey, ShieldedAddress};
use spr_transaction::{
    instructions::transact::{ConfidentialTransaction, SettlementTransfer, Shape, SppProofInputs},
    Address, ExternalData, LocalShieldedKeys, OwnedUtxos, ShieldedKeys, SppProofOutputUtxo,
    WalletUtxo, SOL_MINT,
};
use wasm_sol_engine::{
    address::Address as ReviewAddress,
    bytes::hex,
    codec::{unhex, unhex_array},
    consts::{Key, TAG_TRANSACT},
    hashes::TREE_ID,
    intent::{Intent, Pay, Payee, Program},
    plan::{OutPlan, Plan, Proposal, Role},
};

use crate::wire::{decode_base58, Result};

const COUNTS: [usize; 7] = [1, 2, 3, 4, 5, 6, 8];
const INVALID: &str = "The private Solana payment details could not be prepared.";
const WITNESS: &str = "The private Solana indexer did not provide matching spend proofs.";
const PROOF: &str = "The private Solana proof did not match the prepared payment.";

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct DraftRequest {
    payer: String,
    recipient: String,
    amount: String,
    asset: String,
    expiry: u64,
    public: bool,
    #[serde(default)]
    avoid: Vec<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ExecutionRequest {
    payer: String,
    proposal: String,
    input_ids: Vec<String>,
}

#[derive(Deserialize)]
#[serde(untagged)]
pub(crate) enum SpendRequest {
    Execution(ExecutionRequest),
    Draft(DraftRequest),
}

pub(crate) struct Prepared {
    tip: u64,
    keys: NullifierKey,
    inputs: SppProofInputs,
    terms: Pay,
    plan: Plan,
    note_ids: Vec<String>,
}

pub(crate) struct Assembled {
    transfer: AssembledTransfer,
    terms: Pay,
    plan: Plan,
    note_ids: Vec<String>,
    key_digest: [u8; 32],
}

fn recipient(label: &str, request: &DraftRequest) -> Result<(Payee, Option<ShieldedAddress>)> {
    if request.public {
        if request.asset != "SOL" {
            return Err(INVALID);
        }
        let bytes = decode_base58(&request.recipient).map_err(|_| INVALID)?;
        if label == "mainnet-private" && !wasm_sol_engine::pda::is_on_curve(&bytes) {
            return Err("Enter a public Solana wallet address.");
        }
        return Ok((Payee::Public(bytes), None));
    }
    let raw = match label {
        "mainnet-private" => request
            .recipient
            .strip_prefix("solana-mainnet:")
            .ok_or(INVALID)?,
        "devnet" => request
            .recipient
            .strip_prefix("solana-devnet:")
            .unwrap_or(&request.recipient),
        _ => return Err(INVALID),
    };
    let bytes: [u8; 99] = unhex_array(raw, "shielded recipient").map_err(|_| INVALID)?;
    let address = ShieldedAddress::from_bytes(&bytes).map_err(|_| INVALID)?;
    let review = ReviewAddress {
        signing: bytes[..34].try_into().unwrap(),
        nullifier_pk: bytes[34..66].try_into().unwrap(),
        viewing_pk: bytes[66..].try_into().unwrap(),
    };
    if review.tag().is_none() {
        return Err(INVALID);
    }
    Ok((Payee::Shielded(review), Some(address)))
}

fn select_notes(
    wallet: &OwnedUtxos,
    asset: Address,
    amount: u64,
    avoid: &HashSet<Key>,
) -> Result<Vec<WalletUtxo>> {
    let mut available: Vec<_> = wallet
        .utxos
        .iter()
        .filter(|note| {
            note.tree_id == TREE_ID
                && note.utxo.asset.asset == asset
                && note.utxo.amount > 0
                && note.utxo.ring_program_id.is_none()
                && note.utxo.data.is_empty()
                && note.data_hash.is_none()
                && note.ring_data_hash.is_none()
                && !wallet.spent.contains(&note.nullifier)
                && !avoid.contains(&note.utxo_hash)
        })
        .collect();
    available.sort_by_key(|note| Reverse(note.utxo.amount));
    let mut selected = Vec::new();
    let mut held = 0u128;
    for note in available.into_iter().take(8) {
        held += u128::from(note.utxo.amount);
        selected.push(note.clone());
        if held >= u128::from(amount) && COUNTS.contains(&selected.len()) {
            return Ok(selected);
        }
    }
    Err("The available private Solana notes cannot cover this payment in one proof.")
}

impl Prepared {
    pub(crate) fn build(
        request: SpendRequest,
        wallet: &OwnedUtxos,
        keys: &LocalShieldedKeys,
        nullifier: &NullifierKey,
        label: &str,
        usdc: Address,
        tip: u64,
    ) -> Result<Self> {
        match request {
            SpendRequest::Draft(request) => {
                Self::new(request, wallet, keys, nullifier, label, usdc, tip)
            }
            SpendRequest::Execution(request) => {
                Self::rebuild(request, wallet, keys, nullifier, tip)
            }
        }
    }

    fn rebuild(
        request: ExecutionRequest,
        wallet: &OwnedUtxos,
        keys: &LocalShieldedKeys,
        nullifier: &NullifierKey,
        tip: u64,
    ) -> Result<Self> {
        let payer =
            Address::new_from_array(unhex_array(&request.payer, "executor").map_err(|_| INVALID)?);
        let wire = unhex(&request.proposal, "proposal").map_err(|_| INVALID)?;
        let parsed = Proposal::decode(&wire).map_err(|_| INVALID)?;
        let Intent::Program(Program::Approve { pay }) = parsed.intent else {
            return Err(INVALID);
        };
        let bytes = parsed
            .transact
            .strip_prefix(&[TAG_TRANSACT])
            .ok_or(INVALID)?;
        let first = TransactIxData::deserialize(bytes).map_err(|_| INVALID)?;
        let ids = &request.input_ids;
        if !COUNTS.contains(&ids.len())
            || ids.len() != usize::from(pay.inputs)
            || first.inputs.len() != ids.len()
            || first.outputs.len() != parsed.plan.outputs.len()
            || first.outputs.len() != usize::from(pay.outputs)
            || first.expiry_unix_ts != pay.expiry
            || first.data_hash.is_some()
            || first.ring_data_hash.is_some()
            || !first.messages.is_empty()
            || ids.iter().collect::<HashSet<_>>().len() != ids.len()
        {
            return Err(INVALID);
        }
        let notes = ids
            .iter()
            .zip(&first.inputs)
            .map(|(id, input)| {
                let hash: Key = unhex_array(id, "approved input").map_err(|_| INVALID)?;
                wallet
                    .utxos
                    .iter()
                    .find(|note| {
                        note.utxo_hash == hash
                            && note.tree_id == TREE_ID
                            && note.nullifier == input.nullifier_hash
                            && note.utxo.asset.asset.as_array() == &pay.mint
                            && !wallet.spent.contains(&note.nullifier)
                            && note.utxo.data.is_empty()
                            && note.utxo.ring_program_id.is_none()
                            && note.data_hash.is_none()
                            && note.ring_data_hash.is_none()
                    })
                    .cloned()
                    .ok_or("An approved private Solana note is no longer available.")
            })
            .collect::<Result<Vec<_>>>()?;
        let sender = keys.address().map_err(|_| INVALID)?;
        let recipient = match &pay.payee {
            Payee::Shielded(recipient) => Some(
                ShieldedAddress::from_bytes(
                    &[
                        recipient.signing.as_slice(),
                        &recipient.nullifier_pk,
                        &recipient.viewing_pk,
                    ]
                    .concat()
                    .as_slice()
                    .try_into()
                    .map_err(|_| INVALID)?,
                )
                .map_err(|_| INVALID)?,
            ),
            Payee::Public(_) => None,
            Payee::PublicUsdc(_) => return Err(INVALID),
        };
        let mut tags = Vec::new();
        let outputs = parsed
            .plan
            .outputs
            .iter()
            .zip(&first.outputs)
            .map(|(slot, published)| {
                let OwnerTag::Inline(tag) = published.owner_tag else {
                    return Err(INVALID);
                };
                if published.data.is_none() {
                    return Err(INVALID);
                }
                tags.push(tag);
                let mut output = match slot.role {
                    Role::Payee => SppProofOutputUtxo::new(
                        notes[0].utxo.asset,
                        slot.amount,
                        recipient.ok_or(INVALID)?,
                    )
                    .map_err(|_| INVALID)?,
                    Role::Change => {
                        SppProofOutputUtxo::new(notes[0].utxo.asset, slot.amount, sender)
                            .map_err(|_| INVALID)?
                    }
                    Role::Dummy => SppProofOutputUtxo::default(),
                };
                output.owner_tag = Some(tag);
                output.blinding = slot.blinding;
                Ok(output)
            })
            .collect::<Result<_>>()?;
        let mut external =
            ExternalData::new(first.tx_viewing_pk, first.salt, first.outputs, tags, vec![]);
        external.expiry_unix_ts = first.expiry_unix_ts;
        if let Payee::Public(to) = pay.payee {
            external.interface_transfers.push(SettlementTransfer::Sol {
                is_deposit: false,
                amount: pay.amount,
                user_sol_account: Address::new_from_array(to),
            });
        }
        let inputs = SppProofInputs {
            input_utxos: notes.into_iter().map(Into::into).collect(),
            output_utxos: outputs,
            blinding_seed: parsed.plan.blinding_seed,
            output_tree_id: TREE_ID,
            external_data: external,
            payer,
            cache_accounts: Default::default(),
        };
        if inputs
            .padding_independent_private_tx_hash()
            .map_err(|_| INVALID)?
            != first.private_tx_hash
        {
            return Err(INVALID);
        }
        Ok(Self {
            tip,
            keys: nullifier.clone(),
            inputs,
            terms: pay,
            plan: parsed.plan,
            note_ids: request.input_ids,
        })
    }

    pub(crate) fn new(
        request: DraftRequest,
        wallet: &OwnedUtxos,
        keys: &LocalShieldedKeys,
        nullifier: &NullifierKey,
        label: &str,
        usdc: Address,
        tip: u64,
    ) -> Result<Self> {
        let amount = request.amount.parse::<u64>().map_err(|_| INVALID)?;
        let payer =
            Address::new_from_array(unhex_array(&request.payer, "payer").map_err(|_| INVALID)?);
        if amount == 0 || request.expiry == 0 || request.avoid.len() > 2_048 {
            return Err(INVALID);
        }
        let asset = match request.asset.as_str() {
            "SOL" => SOL_MINT,
            "USDC" => usdc,
            _ => return Err(INVALID),
        };
        let (payee, private_to) = recipient(label, &request)?;
        let avoid = request
            .avoid
            .iter()
            .map(|value| unhex_array(value, "reserved input").map_err(|_| INVALID))
            .collect::<Result<HashSet<Key>>>()?;
        let picked = select_notes(wallet, asset, amount, &avoid)?;
        let note_ids = picked.iter().map(|note| hex(&note.utxo_hash)).collect();
        let count = picked.len();
        let sender = keys.address().map_err(|_| INVALID)?;
        let mut transaction = ConfidentialTransaction::new(picked, payer)
            .and_then(|tx| tx.with_output_tree_id(TREE_ID))
            .map_err(|_| INVALID)?;
        if let Some(to) = private_to {
            if asset == SOL_MINT {
                transaction.transfer_sol(&to, amount).map_err(|_| INVALID)?;
            } else {
                transaction
                    .transfer(&to, asset, amount)
                    .map_err(|_| INVALID)?;
            }
        } else if let Payee::Public(to) = &payee {
            transaction
                .withdraw_sol(amount, Address::new_from_array(*to))
                .map_err(|_| INVALID)?;
        }
        transaction
            .pad_utxos(Shape::new(count, 2), &sender)
            .map_err(|_| INVALID)?;
        let inputs = transaction
            .finalize(&sender)
            .map(|tx| tx.with_expiry_unix_ts(request.expiry))
            .and_then(|tx| tx.encrypt_with_keys(keys))
            .map_err(|_| INVALID)?;
        let plan = Plan {
            blinding_seed: inputs.blinding_seed,
            outputs: inputs
                .output_utxos
                .iter()
                .enumerate()
                .map(|(index, out)| OutPlan {
                    role: if out.is_dummy() {
                        Role::Dummy
                    } else if !request.public && index == 0 {
                        Role::Payee
                    } else {
                        Role::Change
                    },
                    mint: if out.is_dummy() {
                        [0; 32]
                    } else {
                        out.asset.asset.to_bytes()
                    },
                    amount: out.amount,
                    blinding: out.blinding,
                })
                .collect(),
        };
        let terms = Pay {
            expiry: request.expiry,
            inputs: count as u8,
            outputs: 2,
            mint: asset.to_bytes(),
            payee,
            amount,
        };
        Ok(Self {
            tip,
            keys: nullifier.clone(),
            inputs,
            terms,
            plan,
            note_ids,
        })
    }

    pub(crate) fn requests(&self) -> Value {
        let tree = spr_interface::pda::tree(TREE_ID).to_string();
        let request = |method, leaves: Vec<_>| {
            json!({"method": method,
            "params": {"treeAccount": tree, "leaves": leaves}})
        };
        let inputs = &self.inputs.input_utxos;
        json!([
            request(
                "getMerkleProofs",
                inputs
                    .iter()
                    .map(|input| bs58::encode(input.utxo_hash).into_string())
                    .collect()
            ),
            request(
                "getNonInclusionProofs",
                inputs
                    .iter()
                    .map(|input| bs58::encode(input.nullifier).into_string())
                    .collect()
            )
        ])
    }

    pub(crate) fn witness(self, inclusion: Value, exclusion: Value) -> Result<(Assembled, String)> {
        let state: GetMerkleProofsResponse =
            serde_json::from_value(inclusion).map_err(|_| WITNESS)?;
        let excluded: GetNonInclusionProofsResponse =
            serde_json::from_value(exclusion).map_err(|_| WITNESS)?;
        let count = self.inputs.input_utxos.len();
        if state.context.slot < self.tip
            || excluded.context.slot < self.tip
            || state.proofs.len() != count
            || excluded.proofs.len() != count
        {
            return Err(WITNESS);
        }
        let proofs: Vec<_> = state
            .proofs
            .into_iter()
            .zip(excluded.proofs)
            .map(|(state, exclude)| SpendProof {
                state: state_proof(state),
                nullifier: exclusion_proof(exclude),
            })
            .collect();
        let mut transfer =
            assemble_with_dummy_policy(self.inputs, &proofs, &[], false).map_err(|_| WITNESS)?;
        let capture = Capture(Mutex::new(None));
        // The SDK fills the nullifier secret, serializes the witness and calls this in-process backend.
        // The backend defers proof generation until Kotlin has loaded the pinned key.
        let result = transfer.prove(&capture, &self.keys);
        if !matches!(result, Err(ClientError::ProverFailed(_))) {
            return Err(WITNESS);
        }
        let (request, key_digest) = capture
            .0
            .into_inner()
            .map_err(|_| WITNESS)?
            .ok_or(WITNESS)?;
        for input in &mut transfer.prover_inputs.inputs {
            input.nullifier_secret = None;
        }
        let assembled = Assembled {
            transfer,
            terms: self.terms,
            plan: self.plan,
            note_ids: self.note_ids,
            key_digest,
        };
        Ok((assembled, request))
    }
}

struct Capture(Mutex<Option<(String, [u8; 32])>>);

impl Prover for Capture {
    fn prove(&self, request: &dyn ProveRequest) -> std::result::Result<Proof, ClientError> {
        let body = request.body()?;
        let key = request.proving_key()?;
        let deferred =
            || ClientError::ProverFailed(Box::new(std::io::Error::other("Proof deferred.")));
        *self.0.lock().map_err(|_| deferred())? = Some((body.to_string(), key.sha256));
        Err(deferred())
    }
}

impl Assembled {
    pub(crate) fn finish(mut self, proof: Value) -> Result<Value> {
        let key = hex(&self.key_digest);
        if proof["provingKeySha256"].as_str() != Some(key.as_str()) {
            return Err(PROOF);
        }
        let proof = Proof::from_gnark_json(&proof.to_string()).map_err(|_| PROOF)?;
        let checked = self.transfer.accept_proof(proof).map_err(|_| PROOF)?;
        let data = self.transfer.with_proof(checked);
        let mut bytes = vec![TAG_TRANSACT];
        bytes.extend(data.serialize().map_err(|_| PROOF)?);
        Ok(json!({
            "intent": hex(&Intent::Program(Program::Approve { pay: self.terms }).encode()),
            "plan": hex(&self.plan.encode().map_err(|_| PROOF)?),
            "inputIds": self.note_ids,
            "salt": hex(&data.salt),
            "expiry": data.expiry_unix_ts.to_string(),
            "transact": hex(&bytes)
        }))
    }
}

fn context(value: spr_indexer_api::MerkleContext) -> MerkleContext {
    MerkleContext {
        tree_type: value.tree_type,
        tree: Address::new_from_array(value.tree.0.to_bytes()),
    }
}

fn state_proof(value: spr_indexer_api::MerkleProof) -> MerkleProof {
    MerkleProof {
        leaf: value.leaf.0,
        merkle_context: context(value.merkle_context),
        leaf_index: value.leaf_index,
        path: value.path.into_iter().map(|hash| hash.0).collect(),
        root: value.root.0,
        root_seq: value.root_seq,
        root_index: value.root_index,
    }
}

fn exclusion_proof(value: spr_indexer_api::NonInclusionProof) -> NonInclusionProof {
    NonInclusionProof {
        leaf: value.leaf.0,
        merkle_context: context(value.merkle_context),
        low_element: value.low_element.0,
        low_element_index: value.low_element_index,
        high_element: value.high_element.0,
        high_element_index: value.high_element_index,
        path: value.path.into_iter().map(|hash| hash.0).collect(),
        root: value.root.0,
        root_seq: value.root_seq,
        root_index: value.root_index,
    }
}
