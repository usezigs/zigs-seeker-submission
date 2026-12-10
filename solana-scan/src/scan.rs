use std::collections::{BTreeMap, BTreeSet, HashSet, VecDeque};

use serde::Deserialize;
use serde_json::{json, Value};
use spr_interface::{
    pda::spl_asset_registry,
    state::{discriminator::TREE_ACCOUNT_DISCRIMINATOR, SplAssetRegistry},
};
use spr_keypair::{NullifierKey, ShieldedAddress, ViewingKey};
use spr_transaction::{
    verify_owned, Address, AssetRegistry, DecryptionResult, LocalShieldedKeys, OwnedUtxos,
    ShieldedKeys, ShieldedTransaction, SOL_MINT,
};
use wasm_sol_engine::{
    bytes::hex, codec::unhex_array, consts::POOL_DEVNET, frost, hashes::TREE_ID, roles,
};

use crate::payment::{Prepared, SpendRequest};
use crate::wire::{
    decode_base58, decode_base64, deposit_page, transaction_page, Result, PAGE_LIMIT,
};

pub(crate) enum ScanResult {
    Balance(Value),
    Payment(Box<Prepared>),
}

const INVALID_KEYS: &str = "The private Solana viewing keys do not match this wallet.";
const INVALID_ASSET: &str = "The shielded USDC registration could not be verified.";
const INVALID_NOTE: &str = "A private Solana note could not be verified.";
const NULLIFIER_CHUNK: usize = 64;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Account {
    owner: String,
    data: [String; 2],
    executable: bool,
}

pub(crate) fn tree_fee(account: Account) -> Result<u64> {
    let invalid = "The private Solana tree fee could not be verified.";
    if account.owner != Address::new_from_array(POOL_DEVNET).to_string()
        || account.data[1] != "base64"
        || account.executable
    {
        return Err(invalid);
    }
    let data: [u8; 16] = decode_base64(&account.data[0])
        .map_err(|_| invalid)?
        .try_into()
        .map_err(|_| invalid)?;
    // The pinned SPR tree header contains its discriminator, state, tree ID and fee schedule.
    if data[0] != TREE_ACCOUNT_DISCRIMINATOR || data[2..4] != TREE_ID.to_le_bytes() {
        return Err(invalid);
    }
    Ok(u64::from_le_bytes(data[8..].try_into().unwrap()))
}

fn mint(label: &str) -> Result<Address> {
    Ok(Address::new_from_array(
        frost::check_cluster(label)
            .map_err(|_| INVALID_KEYS)?
            .usdc_mint(),
    ))
}

pub(crate) fn registry_address(label: &str) -> Result<String> {
    // Both supported deployments use the same Privacy Rings pool program.
    Ok(spl_asset_registry(&mint(label)?).to_string())
}

fn asset_registry(mint: Address, account: Option<Account>) -> Result<AssetRegistry> {
    let Some(account) = account else {
        return Ok(AssetRegistry::default());
    };
    if account.owner != Address::new_from_array(POOL_DEVNET).to_string()
        || account.data[1] != "base64"
        || account.executable
    {
        return Err(INVALID_ASSET);
    }
    let data = decode_base64(&account.data[0]).map_err(|_| INVALID_ASSET)?;
    let registry = SplAssetRegistry::from_account_bytes(&data).map_err(|_| INVALID_ASSET)?;
    if registry.mint != mint {
        return Err(INVALID_ASSET);
    }
    AssetRegistry::new([(registry.asset_id, mint)]).map_err(|_| INVALID_ASSET)
}

struct BalanceKeys {
    wallet: LocalShieldedKeys,
    legacy: LocalShieldedKeys,
    nullifier: NullifierKey,
}

fn keys(label: &str, seed: &str, group: &str, expected: &str) -> Result<BalanceKeys> {
    let seed = unhex_array(seed, "Solana seed").map_err(|_| INVALID_KEYS)?;
    let group = unhex_array(group, "Solana group").map_err(|_| INVALID_KEYS)?;
    let row = frost::check_cluster(label).map_err(|_| INVALID_KEYS)?;
    let legacy = roles::derive(&seed, &group).map_err(|_| INVALID_KEYS)?;
    let wallet = roles::derive_pda(row, &seed, &group).map_err(|_| INVALID_KEYS)?;
    let expected: [u8; 99] =
        unhex_array(expected, "private receive address").map_err(|_| INVALID_KEYS)?;
    if wallet.address != expected {
        return Err(INVALID_KEYS);
    }
    let view = ViewingKey::from_bytes(&legacy.viewing_sk);
    let for_address = |address: &[u8], nullifier| {
        let address = ShieldedAddress::from_bytes(address.try_into().map_err(|_| INVALID_KEYS)?)
            .map_err(|_| INVALID_KEYS)?;
        let key = NullifierKey::from_secret(nullifier);
        if key.pubkey().map_err(|_| INVALID_KEYS)? != address.nullifier_pubkey {
            return Err(INVALID_KEYS);
        }
        LocalShieldedKeys::new(address, vec![view.clone()], key).map_err(|_| INVALID_KEYS)
    };
    Ok(BalanceKeys {
        wallet: for_address(&wallet.address, wallet.nullifier_secret)?,
        legacy: for_address(&legacy.address, legacy.nullifier_secret)?,
        nullifier: NullifierKey::from_secret(wallet.nullifier_secret),
    })
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Stream {
    Tags,
    Deposits,
    Nullifiers,
}

type EventKey = ([u8; 64], Vec<(u16, u64, [u8; 32])>, Vec<[u8; 32]>);

pub(crate) struct Scan {
    tip: u64,
    stream: Stream,
    tags: Vec<String>,
    token: Option<String>,
    queried: BTreeSet<[u8; 32]>,
    pending: VecDeque<[u8; 32]>,
    active: Vec<String>,
    seen: HashSet<EventKey>,
    keys: BalanceKeys,
    wallet: DecryptionResult,
    legacy: DecryptionResult,
    mint: Address,
    assets: AssetRegistry,
    expected_deposits: BTreeMap<[u8; 64], u64>,
    expected_inputs: Vec<[u8; 32]>,
    historical_inputs: bool,
    draft: Option<SpendRequest>,
    label: String,
}

impl Scan {
    pub(crate) fn new(
        tip: u64,
        label: &str,
        seed: &str,
        group: &str,
        expected: &str,
        account: Option<Account>,
    ) -> Result<Self> {
        let keys = keys(label, seed, group, expected)?;
        let mut tags = BTreeSet::new();
        for key in [&keys.wallet, &keys.legacy] {
            let address = key.address().map_err(|_| INVALID_KEYS)?;
            tags.insert(
                address
                    .signing_pubkey
                    .confidential_view_tag()
                    .map_err(|_| INVALID_KEYS)?,
            );
            tags.insert(address.viewing_pubkey.u());
        }
        let mint = mint(label)?;
        Ok(Self {
            tip,
            stream: Stream::Tags,
            tags: tags.into_iter().map(base58).collect(),
            token: None,
            queried: BTreeSet::new(),
            pending: VecDeque::new(),
            active: Vec::new(),
            seen: HashSet::new(),
            keys,
            wallet: DecryptionResult::default(),
            legacy: DecryptionResult::default(),
            mint,
            assets: asset_registry(mint, account)?,
            expected_deposits: BTreeMap::new(),
            expected_inputs: Vec::new(),
            historical_inputs: false,
            draft: None,
            label: label.to_string(),
        })
    }

    pub(crate) fn expect_deposits(&mut self, receipts: BTreeMap<String, u64>) -> Result<()> {
        if receipts.len() > 128 {
            return Err("The number of private Solana deposits is too large.");
        }
        self.expected_deposits = receipts
            .into_iter()
            .map(|(signature, amount)| Ok((decode_base58(&signature)?, amount)))
            .collect::<Result<_>>()?;
        Ok(())
    }

    pub(crate) fn expect_inputs(&mut self, ids: Vec<String>, historical: bool) -> Result<()> {
        if ids.len() > 18 || ids.iter().collect::<HashSet<_>>().len() != ids.len() {
            return Err(INVALID_NOTE);
        }
        self.historical_inputs = historical;
        self.expected_inputs = ids
            .iter()
            .map(|id| unhex_array(id, "input ID").map_err(|_| INVALID_NOTE))
            .collect::<Result<_>>()?;
        Ok(())
    }

    pub(crate) fn draft(&mut self, terms: Option<SpendRequest>) {
        self.draft = terms;
    }

    pub(crate) fn request(&self) -> Value {
        let (method, key, values) = match self.stream {
            Stream::Tags => ("getShieldedTransactionsByTags", "tags", &self.tags),
            Stream::Deposits => ("getEncryptedUtxosByTags", "tags", &self.tags),
            Stream::Nullifiers => (
                "getShieldedTransactionsByNullifiers",
                "nullifiers",
                &self.active,
            ),
        };
        let mut params = json!({
            (key): values, "limit": PAGE_LIMIT, "minContextSlot": self.tip, "filters": { "slot": { "lte": self.tip } },
        });
        if let Some(token) = &self.token {
            params["paginationToken"] = json!(token);
        }
        json!({ "method": method, "params": params })
    }

    pub(crate) fn advance(&mut self, response: &str) -> Result<Option<ScanResult>> {
        let parse = if self.stream == Stream::Deposits {
            deposit_page
        } else {
            transaction_page
        };
        let (mut events, token) = parse(response, self.token.as_deref(), self.tip)?;
        if self.stream == Stream::Nullifiers {
            let requested: HashSet<_> = self.active.iter().map(String::as_str).collect();
            if events.iter().any(|event| {
                !event
                    .nullifiers
                    .iter()
                    .any(|nullifier| requested.contains(base58(*nullifier).as_str()))
            }) {
                return Err("The private Solana indexer returned unrelated spend history.");
            }
        }
        events.retain(|event| self.seen.insert(event_key(event)));
        self.wallet
            .extend(&self.keys.wallet, &events, &self.assets)
            .map_err(|_| INVALID_NOTE)?;
        self.legacy
            .extend(&self.keys.legacy, &events, &self.assets)
            .map_err(|_| INVALID_NOTE)?;
        self.token = token;
        if self.token.is_some() {
            return Ok(None);
        }
        match self.stream {
            Stream::Tags => {
                self.stream = Stream::Deposits;
                Ok(None)
            }
            Stream::Deposits | Stream::Nullifiers => self.find_spends_or_finish(),
        }
    }

    fn find_spends_or_finish(&mut self) -> Result<Option<ScanResult>> {
        if self.pending.is_empty() {
            let wallet = verify_owned(&self.keys.wallet, &self.wallet).map_err(|_| INVALID_NOTE)?;
            let legacy = verify_owned(&self.keys.legacy, &self.legacy).map_err(|_| INVALID_NOTE)?;
            self.pending = [&wallet, &legacy]
                .into_iter()
                .flat_map(|owner| {
                    owner
                        .utxos
                        .iter()
                        .filter(|note| !owner.spent.contains(&note.nullifier))
                })
                .map(|note| note.nullifier)
                .filter(|nullifier| self.queried.insert(*nullifier))
                .collect();
            if self.pending.is_empty() {
                if let Some(terms) = self.draft.take() {
                    let payment = Prepared::build(
                        terms,
                        &wallet,
                        &self.keys.wallet,
                        &self.keys.nullifier,
                        &self.label,
                        self.mint,
                        self.tip,
                    )?;
                    return Ok(Some(ScanResult::Payment(Box::new(payment))));
                }
                return Ok(Some(ScanResult::Balance(json!({
                    "slot": self.tip,
                    "lamports": balance(&wallet, SOL_MINT)?.to_string(),
                    "usdc": balance(&wallet, self.mint)?.to_string(),
                    "legacyLamports": balance(&legacy, SOL_MINT)?.to_string(),
                    "deposits": self.indexed_deposits(&wallet),
                    "inputs": self.spend_inputs(&wallet)?,
                }))));
            }
        }
        self.stream = Stream::Nullifiers;
        self.active = (0..NULLIFIER_CHUNK)
            .map_while(|_| self.pending.pop_front())
            .map(base58)
            .collect();
        Ok(None)
    }

    fn indexed_deposits(&self, wallet: &OwnedUtxos) -> BTreeMap<String, u64> {
        // A deposit remains indexed after its note is spent. The receipt is bound to the
        // signed transaction ID, amount and owned note commitment, not to a balance change.
        wallet
            .utxos
            .iter()
            .filter_map(|note| {
                let signature = note.tx_signature.as_array();
                let amount = self.expected_deposits.get(signature)?;
                (note.utxo.asset.asset == SOL_MINT && note.utxo.amount == *amount)
                    .then(|| (bs58::encode(signature).into_string(), note.slot))
            })
            .collect()
    }

    fn spend_inputs(&self, wallet: &OwnedUtxos) -> Result<Vec<Value>> {
        self.expected_inputs
            .iter()
            .map(|id| {
                let note = wallet
                    .utxos
                    .iter()
                    .find(|note| {
                        note.utxo_hash == *id
                            && note.tree_id == TREE_ID
                            && note.utxo.ring_program_id.is_none()
                            && note.data_hash.is_none()
                            && note.ring_data_hash.is_none()
                            && (self.historical_inputs || !wallet.spent.contains(&note.nullifier))
                    })
                    .ok_or("This device could not verify every input of the private payment.")?;
                Ok(json!({
                    "mint": hex(note.utxo.asset.asset.as_array()),
                    "amount": note.utxo.amount.to_string(),
                    "blinding": hex(&note.utxo.blinding),
                }))
            })
            .collect()
    }
}

fn base58(bytes: [u8; 32]) -> String {
    bs58::encode(bytes).into_string()
}

fn event_key(event: &ShieldedTransaction) -> EventKey {
    let outputs = event
        .output_slots
        .iter()
        .map(|slot| {
            let context = &slot.output_context;
            (context.tree_id, context.leaf_index, context.hash)
        })
        .collect();
    (
        *event.tx_signature.as_array(),
        outputs,
        event.nullifiers.clone(),
    )
}

fn balance(notes: &OwnedUtxos, mint: Address) -> Result<u64> {
    let default_ring_sol = mint == SOL_MINT;
    notes
        .utxos
        .iter()
        .filter(|note| {
            note.utxo.asset.asset == mint
                && (!default_ring_sol || note.utxo.ring_program_id.is_none())
                && !notes.spent.contains(&note.nullifier)
        })
        .try_fold(0u64, |total, note| {
            total.checked_add(note.utxo.amount).ok_or(INVALID_NOTE)
        })
}
