package app.zigs.android

internal enum class GuideLesson(val label: String, val question: String, val prompt: String) {
    PaymentPrivacy("Payment privacy", "Who can see this Zcash payment?",
        "Choose a recipient type to see what the public chain records."),
    DepositPrivacy("Deposit privacy", "Who can see this Zcash deposit?",
        "Compare two sources paying the same shielded recipient."),
    Approvals("Approvals", "How do device approvals work?",
        "This example wallet needs any two of three distinct signing devices."),
    Recovery("Recovery", "What if you lose a device?",
        "This example wallet needs any two of three distinct shares. Start with B and C missing."),
}

internal data class GuideOutcome(val choice: String, val title: String, val explanation: String, val facts: List<GuideFact>)

internal data class GuideFact(val label: String, val value: String)

internal fun GuideLesson.outcomes(): List<GuideOutcome> = when (this) {
    GuideLesson.PaymentPrivacy -> listOf(
        GuideOutcome("Shielded recipient", "The recipient address and amount are shielded",
            "The recipient and authorized wallet readers can read an encrypted memo.",
            listOf(GuideFact("Recipient address", "Shielded"), GuideFact("Amount", "Shielded"),
                GuideFact("Memo", "Encrypted"))),
        GuideOutcome("Transparent recipient", "The recipient address and amount are public",
            "Shielded inputs and change can stay protected. A transparent recipient cannot receive a memo.",
            listOf(GuideFact("Recipient address", "Public"), GuideFact("Amount", "Public"),
                GuideFact("Memo", "Unavailable"))),
    )
    GuideLesson.DepositPrivacy -> listOf(
        GuideOutcome("Shielded source", "Both ends are shielded",
            "This example stays inside one shielded pool. The public chain does not show the sender address, recipient address or amount.",
            listOf(GuideFact("Source address", "Shielded"), GuideFact("Recipient address", "Shielded"),
                GuideFact("Amount", "Shielded"))),
        GuideOutcome("Transparent source", "The source and amount entering the pool are public",
            "The public chain shows the transparent source and the net amount entering the shielded pool. The receiving address stays shielded.",
            listOf(GuideFact("Source address", "Public"), GuideFact("Recipient address", "Shielded"),
                GuideFact("Amount entering the pool", "Public"))),
    )
    GuideLesson.Approvals -> listOf(
        GuideOutcome("One approval", "The payment needs another approval",
            "Device A has approved. One more distinct device must review and approve the payment.",
            listOf(GuideFact("Device A", "Approved"), GuideFact("Device B", "Waiting"), GuideFact("Device C", "Waiting"))),
        GuideOutcome("Two approvals", "A and B meet the approval rule",
            "Two distinct devices approved this payment. The devices still need to sign and submit it.",
            listOf(GuideFact("Device A", "Approved"), GuideFact("Device B", "Approved"), GuideFact("Device C", "Waiting"))),
        GuideOutcome("One unavailable", "A and C meet the same rule",
            "Device B is unavailable. Devices A and C approved. The rule still requires two distinct approvals.",
            listOf(GuideFact("Device A", "Approved"), GuideFact("Device B", "Unavailable"), GuideFact("Device C", "Approved"))),
    )
    GuideLesson.Recovery -> listOf(
        GuideOutcome("B and C missing", "Only A is available",
            "One distinct share is available. Payments stop because the rule requires two.",
            listOf(GuideFact("Share A", "Available"), GuideFact("Share B", "Missing"), GuideFact("Share C", "Missing"))),
        GuideOutcome("Copy A", "A copy still counts as one share",
            "The copy has the same signing identity as A. Payments remain blocked.",
            listOf(GuideFact("Copies of A", "One distinct share"), GuideFact("Share B", "Missing"),
                GuideFact("Share C", "Missing"))),
        GuideOutcome("Restore original B", "A and B can meet the approval rule",
            "Restore and verify B’s original share with its encrypted file and separate passphrase. C is still missing.",
            listOf(GuideFact("Share A", "Available"), GuideFact("Share B", "Restored and verified"),
                GuideFact("Share C", "Missing"))),
    )
}

internal val paymentQuestions = listOf(
    GuideFact("What does a payment need?",
        "The wallet states how many devices must approve. Selected devices sign together with the wallet open. Zcash also needs a proof and submission. Solana follows its own sending steps."),
    GuideFact("What if a device is lost?",
        "Keep the devices and recovery files that still work. Restore enough distinct signing shares to meet the rule. If the remaining devices already meet the rule, they can approve moving funds to a new wallet. Move assets on each chain separately."),
    GuideFact("Where is my recovery file?",
        "Open Android’s Files app and look in the folder you chose when saving. One encrypted file can include Zcash and Solana if both were ready. Store the file and passphrase separately and use Check recovery file to verify it."),
    GuideFact("Does my screen lock replace a recovery file?",
        "The screen lock unlocks encrypted app data on this device. Recovery files and their passphrases restore signing access on another device. Verify the restored share against the wallet before relying on it."),
    GuideFact("Do other devices need to stay open?",
        "All devices join during setup. Selected devices and the device coordinating a payment must be open while they sign. Check Approvals directly when you are waiting on a payment."),
    GuideFact("What happens when I cancel?",
        "Cancel ends the approval request for the wallet. A signed transaction held by someone else can still be submitted. Check Activity before starting another payment if the previous outcome is uncertain."),
    GuideFact("Why is my payment taking time?",
        "Check Approvals or Activity for its current state. Approving, signing, proving, submission and network confirmation are separate. Check the first payment before proposing another if the outcome is uncertain."),
)

internal val walletOperationQuestions = listOf(
    GuideFact("How do I recover a swap?",
        "Open Swap in the same wallet and resume tracking from Saved swaps. Check the source, payout and refund transactions before paying again. Confirm the payout in the destination wallet."),
    GuideFact("How do I replace devices?",
        "Keep or restore enough distinct devices for the existing rule. Verify your new wallet, move each asset under the old rule and update future receiving addresses after the move."),
)

internal val privacyQuestions = listOf(
    GuideFact("What can the services see?",
        "The relay stores encrypted wallet records and can see connection timing and IP addresses. Chain providers see requests and submitted transactions. People with access to the shared wallet can read its activity. Private Solana still exposes payee owner keys and public deposits and withdrawals."),
    GuideFact("How can I read incoming payment memos?",
        "Open Incoming payment memos under Privacy & data in Settings. Reading a memo asks the chain service for the full paying transaction. This reveals which transactions pay the wallet. Previously downloaded memos stay on this device when retrieval is turned off."),
    GuideFact("How do private conversations work?",
        "Wallet conversations and direct chats use separate encryption secrets. Your device signs its messages and checks incoming signatures against the sender’s saved key. Share contact links privately. A leaked conversation secret can expose older messages."),
    GuideFact("Which networks does Zigs use?",
        "Zcash Testnet and Solana Devnet use test coins. Mainnet uses real funds. Public Solana balances and payments are visible on chain. Private Solana transfers hide the amount while still exposing payee owner keys and public deposits and withdrawals."),
    GuideFact("Has Zigs been audited?",
        "Zigs is under active development and has not completed an independent security audit. Software defects, compromised devices and dependency failures can put funds at risk."),
    GuideFact("How is the private Solana program managed?",
        "The Zigs owner holds the upgrade key for the private Solana approvals program. That key can replace the program and could move private wallet funds. This authority is outside the wallet approval rule."),
)
