//! The history wire used by the web wallet's pinned Photon deployment.

use base64::prelude::{Engine, BASE64_STANDARD};
use serde::{de::DeserializeOwned, Deserialize};
use spr_keypair::X25519Pubkey;
use spr_transaction::{OutputContext, OutputSlot, ShieldedTransaction};

pub(crate) type Result<T> = std::result::Result<T, &'static str>;

const MALFORMED: &str = "The private Solana indexer returned unreadable history.";
pub(crate) const PAGE_LIMIT: usize = 64;

pub(crate) fn decode_base64(value: &str) -> Result<Vec<u8>> {
    BASE64_STANDARD.decode(value).map_err(|_| MALFORMED)
}

fn base64_array<const N: usize>(value: String) -> Result<[u8; N]> {
    decode_base64(&value)?.try_into().map_err(|_| MALFORMED)
}

pub(crate) fn decode_base58<const N: usize>(value: &str) -> Result<[u8; N]> {
    let mut bytes = [0; N];
    if bs58::decode(value)
        .onto(bytes.as_mut_slice())
        .map_err(|_| MALFORMED)?
        != N
    {
        return Err(MALFORMED);
    }
    Ok(bytes)
}

#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
struct Position {
    slot: u64,
    signature: [u8; 64],
}

impl Position {
    fn new(slot: u64, signature: &str) -> Result<Self> {
        Ok(Self {
            slot,
            signature: decode_base58(signature)?,
        })
    }

    fn from_token(token: &str) -> Result<Self> {
        let (version, rest) = token.split_once(':').ok_or(MALFORMED)?;
        let (slot, signature) = rest.split_once(':').ok_or(MALFORMED)?;
        let value: u64 = slot.parse().map_err(|_| MALFORMED)?;
        if version != "1" || slot != value.to_string() {
            return Err(MALFORMED);
        }
        Self::new(value, signature)
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Page<T> {
    context: Context,
    data: Vec<T>,
    #[serde(deserialize_with = "Option::deserialize")]
    pagination_token: Option<String>,
}

#[derive(Deserialize)]
struct Context {
    slot: u64,
}

trait Group {
    fn position(&self) -> Result<Position>;
    fn transactions(self, position: Position) -> Result<Vec<ShieldedTransaction>>;
}

fn page<T: Group + DeserializeOwned>(
    encoded: &str,
    previous: Option<&str>,
    tip: u64,
) -> Result<(Vec<ShieldedTransaction>, Option<String>)> {
    let page: Page<T> = serde_json::from_str(encoded).map_err(|_| MALFORMED)?;
    if page.context.slot < tip {
        return Err("The private Solana indexer has not reached the wallet’s chain slot.");
    }
    if page.data.len() > PAGE_LIMIT {
        return Err(MALFORMED);
    }
    let mut last = previous.map(Position::from_token).transpose()?;
    let mut events = Vec::new();
    for group in page.data {
        let at = group.position()?;
        if at.slot > tip || last.is_some_and(|position| at <= position) {
            return Err(MALFORMED);
        }
        last = Some(at);
        events.extend(group.transactions(at)?);
    }
    if let Some(token) = &page.pagination_token {
        if previous == Some(token.as_str()) || Some(Position::from_token(token)?) != last {
            return Err(MALFORMED);
        }
    }
    Ok((events, page.pagination_token))
}

pub(crate) fn transaction_page(
    encoded: &str,
    previous: Option<&str>,
    tip: u64,
) -> Result<(Vec<ShieldedTransaction>, Option<String>)> {
    page::<EventGroup>(encoded, previous, tip)
}

pub(crate) fn deposit_page(
    encoded: &str,
    previous: Option<&str>,
    tip: u64,
) -> Result<(Vec<ShieldedTransaction>, Option<String>)> {
    page::<DepositGroup>(encoded, previous, tip)
}

#[derive(Deserialize)]
struct EventGroup {
    slot: u64,
    signature: String,
    events: Vec<Event>,
}

impl Group for EventGroup {
    fn position(&self) -> Result<Position> {
        Position::new(self.slot, &self.signature)
    }

    fn transactions(self, position: Position) -> Result<Vec<ShieldedTransaction>> {
        self.events
            .into_iter()
            .filter(|event| !event.proofless)
            .map(|event| event.transaction(position))
            .collect()
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Event {
    slot: u64,
    tx_signature: String,
    event_index: Option<u16>,
    tx_viewing_pk: Option<String>,
    salt: Option<String>,
    output_slots: Vec<Slot>,
    nullifiers: Vec<String>,
    proofless: bool,
    ring_config: Option<String>,
    ring_program_id: Option<String>,
}

impl Event {
    fn transaction(self, position: Position) -> Result<ShieldedTransaction> {
        if Position::new(self.slot, &self.tx_signature)? != position
            || self.output_slots.len() > 255
            || self.nullifiers.len() > 255
        {
            return Err(MALFORMED);
        }
        let tx_viewing_pk = self
            .tx_viewing_pk
            .map(|value| X25519Pubkey::from_bytes(base64_array(value)?).map_err(|_| MALFORMED))
            .transpose()?;
        let address = |value: String| value.parse().map_err(|_| MALFORMED);
        Ok(ShieldedTransaction {
            slot: self.slot,
            tx_signature: position.signature.into(),
            event_index: self.event_index,
            tx_viewing_pk,
            salt: self.salt.map(base64_array).transpose()?,
            output_slots: self
                .output_slots
                .into_iter()
                .map(Slot::decode)
                .collect::<Result<_>>()?,
            // Message slots do not affect balances or spend detection.
            messages: Vec::new(),
            nullifiers: self
                .nullifiers
                .iter()
                .map(|value| decode_base58(value))
                .collect::<Result<_>>()?,
            proofless: false,
            ring_config: self.ring_config.map(address).transpose()?,
            ring_program_id: self.ring_program_id.map(address).transpose()?,
        })
    }
}

#[derive(Deserialize)]
struct DepositGroup {
    slot: u64,
    signature: String,
    outputs: Vec<Deposit>,
}

impl Group for DepositGroup {
    fn position(&self) -> Result<Position> {
        Position::new(self.slot, &self.signature)
    }

    fn transactions(self, position: Position) -> Result<Vec<ShieldedTransaction>> {
        self.outputs
            .into_iter()
            .filter(|output| output.tx_viewing_pk.is_none() && output.salt.is_none())
            .map(|output| output.transaction(position))
            .collect()
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Deposit {
    slot: u64,
    tx_signature: String,
    output_slot: Slot,
    tx_viewing_pk: Option<String>,
    salt: Option<String>,
}

impl Deposit {
    fn transaction(self, position: Position) -> Result<ShieldedTransaction> {
        if Position::new(self.slot, &self.tx_signature)? != position {
            return Err(MALFORMED);
        }
        Ok(ShieldedTransaction {
            slot: self.slot,
            tx_signature: position.signature.into(),
            event_index: None,
            tx_viewing_pk: None,
            salt: None,
            output_slots: vec![self.output_slot.decode()?],
            messages: Vec::new(),
            nullifiers: Vec::new(),
            proofless: true,
            ring_config: None,
            ring_program_id: None,
        })
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Slot {
    view_tag: String,
    output_context: SlotContext,
    payload: String,
}

impl Slot {
    fn decode(self) -> Result<OutputSlot> {
        Ok(OutputSlot {
            view_tag: decode_base58(&self.view_tag)?,
            output_context: OutputContext {
                hash: decode_base58(&self.output_context.hash)?,
                tree_id: self.output_context.tree_id,
                leaf_index: self.output_context.leaf_index,
            },
            payload: decode_base64(&self.payload)?,
        })
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SlotContext {
    hash: String,
    tree_id: u16,
    leaf_index: u64,
}
