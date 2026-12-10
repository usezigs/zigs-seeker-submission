package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainnetWalletTest {
    @Test
    fun mainnetRulesRequireTwoOfThreeForABatch() = exerciseWallet(makePublic = false)

    @Test
    fun testnetNamePaymentChecksTheRegistryOnBothDevices() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticZecOperation") == "zec-names")
        exerciseWallet(makePublic = false, namesOnly = true)
    }

    @Test
    fun privateZecMovesToTheWalletPublicBalance() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticMakeZecPublic") == "1")
        exerciseWallet(makePublic = true)
    }

    @Test
    fun trackedRequestsReuseOneProposalAndMatchAChainReceipt() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticTrackedRequests") == "1")
        exerciseWallet(makePublic = false, trackedRequests = true)
    }

    @Test
    fun recoveryChecksKeepTheShareAndPublishSignedProgress() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticSecurity") == "1")
        exerciseWallet(makePublic = false, securityOnly = true)
    }

    @Test
    fun incomingPreviewBecomesTheSameMinedReceipt() = exerciseWallet(makePublic = false, mempoolOnly = true)

    @Test
    fun oneDeviceCanSetUpPayAndRecover() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticApprovalRules") == "1")
        exerciseWallet(makePublic = false, singleApprovalDevices = 1)
    }

    @Test
    fun aSecondDeviceCanPayWithoutTheProposerApproving() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticApprovalRules") == "1")
        exerciseWallet(makePublic = false, singleApprovalDevices = 2)
    }

    private fun exerciseWallet(
        makePublic: Boolean, trackedRequests: Boolean = false, securityOnly: Boolean = false, mempoolOnly: Boolean = false,
        singleApprovalDevices: Int? = null, namesOnly: Boolean = false,
    ) = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("mixedFixture") == "1")
        val args = InstrumentationRegistry.getArguments()
        val swapFundingCase = !makePublic && args.getString("syntheticZecSwapFunding") == "1"
        val solSwapCase = !makePublic && args.getString("syntheticSolSwapFunding") == "1"
        val network = if ((makePublic || mempoolOnly || singleApprovalDevices != null || namesOnly) &&
            args.getString("fixtureNetwork") == "testnet") WalletNetwork.Testnet
            else WalletNetwork.Mainnet
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = "http://127.0.0.1:18808/".toHttpUrl()
        val relay = "http://127.0.0.1:18787/".toHttpUrl()
        val client = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).build()
        val light = LightWallet(client, fixture, network)
        light.verifyNetwork()
        assertThrows(WalletFlowError::class.java) {
            val other = if (network == WalletNetwork.Mainnet) WalletNetwork.Testnet else WalletNetwork.Mainnet
            LightWallet(client, fixture, other).verifyNetwork()
        }
        val zecOperation = args.getString("syntheticZecOperation")
        val twoDevices = swapFundingCase || solSwapCase || makePublic || trackedRequests || mempoolOnly || namesOnly ||
            zecOperation == "zec-send-hold-all"
        val rules = if (singleApprovalDevices != null) WalletRules(singleApprovalDevices, 1, network)
        else WalletRules(if (twoDevices) 2 else 3, 2, network)
        val secret = randomBytes(32).base64Url()
        val group = RelayAuth.namespace(RelayAuth.credential(secret))
        val aliases = List(rules.devices) { "zigs-test-" + randomBytes(8).hex() }
        val devices = aliases.mapIndexed { i, alias ->
            val (publicKey, privateKey) = SeatSigner.generate()
            val box = RustEngine.document("boxKeypair")
            val local = doc("uid" to randomBytes(16).hex(), "signerName" to "Synthetic signer ${i + 1}",
                "signPk" to publicKey, "signSk" to privateKey, "boxPk" to box.getString("pk"), "boxSk" to box.getString("sk"))
            val saved = doc("group" to group, "key" to secret,
                "seat" to if (i == 0) 1 else 0, "password" to "", "walletName" to "Synthetic Zcash wallet",
                "creating" to (i == 0), "rules" to rules.writeTo(JSONObject()), "pins" to JSONObject(),
                "local" to local)
            if (i == 0 && args.getString("syntheticWebsiteWallet") == "1") {
                saved.reserveForWebsite("https://merchant.example.invalid")
            }
            SharedWallet(WalletVault(context, alias), saved, client, relay)
        }
        val scanner = ChainScan(group, light)
        val controllers = devices.map { WalletSetup(it, light::height) }
        val wallets = arrayOfNulls<JSONObject>(rules.devices)
        try {
            devices.forEach { it.relay.awaitSnapshot() }
            val comparisons = arrayOfNulls<String>(rules.devices)
            eventually("Zcash wallet verification") {
                devices.forEachIndexed { i, device ->
                    val step = controllers[i].advance(device.records())
                    if (step.canConfirm) comparisons[i] = step.number
                    wallets[i] = step.wallet
                }
                if (comparisons.all { it != null }) {
                    assertEquals(1, comparisons.toSet().size)
                    devices.forEachIndexed { i, d ->
                        if (!d.local.has("confirmed")) controllers[i].confirm(checkNotNull(comparisons[i]), d.records())
                    }
                }
                wallets.all { it != null }
            }
            assertEquals(rules.seats.toSet(), devices.map { it.index }.toSet())
            val wallet = checkNotNull(wallets[0])
            assertTrue(wallet.getString("address").startsWith(network.addressPrefix))
            assertTrue(wallets.all { it?.getString("address") == wallet.getString("address") })
            val ordered = devices.sortedBy(SharedWallet::index)
            if (singleApprovalDevices != null) {
                verifyOneApproval(ordered, wallet, scanner, light, fixture, client)
                return@runBlocking
            }
            if (mempoolOnly) {
                verifyIncomingPreview(group, wallet, scanner, network, fixture, client)
                return@runBlocking
            }
            if (securityOnly) {
                verifyRecoveryChecks(ordered, wallet, fixture, client)
                return@runBlocking
            }
            if (solSwapCase) {
                scanner.sync(wallet)
                val public = setUpPublicSolana(ordered, fixture, client)
                verifySolSwapFunding(ordered, public, wallet, scanner, fixture, client)
                return@runBlocking
            }
            val replacement = args.getString("syntheticWalletReplacement") == "1"
            val publicMax = args.getString("syntheticPublicZecMax") == "1"
            val renewal = zecOperation == "zec-renewal"
            val sendHold = zecOperation in setOf("zec-send-hold", "zec-send-hold-all", "zec-recovery")
            val deadline = zecOperation == "zec-deadline"
            val freshRenewal = zecOperation == "zec-repropose"
            val publicZec = if (swapFundingCase || trackedRequests || replacement || publicMax || renewal || namesOnly ||
                sendHold || deadline || freshRenewal) null
                else verifyPublicZec(ordered, light, fixture, client)
            val fund = Request.Builder().url(fixture.newBuilder().addPathSegment("fund").build())
                .post(wallet.getString("orchard_fvk").toRequestBody()).build()
            client.newCall(fund).execute().use { assertTrue(it.isSuccessful) }
            assertEquals(1_000_000L, scanner.sync(wallet).getLong("spendable"))
            if (namesOnly) {
                verifyZcashNamePayment(ordered, wallet, scanner, light, fixture, client)
                return@runBlocking
            }
            if (renewal) {
                verifyPriorityZecRenewal(ordered, wallet, scanner, light, fixture, client)
                return@runBlocking
            }
            if (sendHold) {
                verifyZecSendHold(ordered, wallet, scanner, light, fixture, client, zecOperation == "zec-recovery")
                return@runBlocking
            }
            if (deadline) {
                verifyZecDeadline(ordered, wallet, scanner, light, fixture, client)
                return@runBlocking
            }
            if (freshRenewal) {
                verifyUnsignedZecReproposal(ordered, wallet, scanner, light, fixture, client)
                return@runBlocking
            }
            if (publicMax) {
                val count = if (zecOperation == "zec-resend") {
                    { request(fixture, client, "payment-attempts").toInt() }
                } else null
                val receiptMode: ((String) -> Unit)? = if (zecOperation == "zec-resend") {
                    { mode -> request(fixture, client, "raw-receipt-mode", mode) }
                } else null
                verifyPublicZecMaximum(ordered, wallet, scanner, light, count, receiptMode)
                return@runBlocking
            }
            if (replacement) {
                val expire: ((Long) -> Unit)? = if (zecOperation == "wallet-replacement-renewal") {
                    { height -> request(fixture, client, "expire-zec-payment",
                        doc("height" to height, "fvk" to wallet.getString("orchard_fvk")).toString()) }
                } else null
                verifyReplacementWallet(ordered, wallet, scanner, light, client, expire)
                return@runBlocking
            }
            if (trackedRequests) {
                verifyTrackedRequests(ordered, wallet, scanner, light, fixture, client)
                return@runBlocking
            }
            if (makePublic) {
                verifyZecMakePublic(ordered, checkNotNull(publicZec), wallet, scanner, light, fixture, client)
                return@runBlocking
            }
            if (swapFundingCase) {
                verifyZecSwapFunding(ordered, wallet, scanner, light, fixture, client)
                return@runBlocking
            }
            val origin = devices.first { it.index == 1 }
            val alternate = devices.first { it.index == 3 }
            val first = WalletPayments(origin, scanner, light)
            val second = WalletPayments(alternate, scanner, light)
            val sender = WalletMessages(origin, client, relay, "")
            val receiver = WalletMessages(alternate, client, relay, "")
            try {
                sender.send("wallet", "Synthetic message / checked 🦓", origin.records())
                eventually {
                    receiver.read("wallet", alternate.records()).singleOrNull()?.text ==
                        "Synthetic message / checked 🦓"
                }
            } finally {
                sender.close()
                receiver.close()
            }
            val payees = listOf(
                PaymentRecipient(RustEngine.document("accountNew", "mainnet").getString("address"), 100_000, "First"),
                PaymentRecipient(RustEngine.document("accountNew", "mainnet").getString("address"), 45_000, "Second"),
            )
            val draft = first.prepare(payees, origin.records(), wallet)
            assertEquals(payees, draft.review.recipients)
            first.request(draft, origin.records(), wallet)
            first.approve(draft.review, origin.records(), wallet)
            first.advance(origin.records(), wallet)
            assertTrue(!first.items(origin.records(), wallet).single().canBuildProof)
            eventually { second.items(alternate.records(), wallet).any { it.canApprove } }
            second.approve(draft.review, alternate.records(), wallet)
            eventually {
                first.advance(origin.records(), wallet)
                second.advance(alternate.records(), wallet)
                first.items(origin.records(), wallet).single().canBuildProof
            }
            first.proveAndSubmitForFixture(origin, draft.review, wallet)
            scanner.sync(wallet)
            assertTrue(scanner.confirmed(draft.review.txid))
            val incoming = scanner.received(WalletNetwork.Mainnet).first()
            assertTrue(incoming.confirmed && incoming.height <= scanner.tip && incoming.estimatedAt != null)
            eventually {
                first.items(origin.records(), wallet).singleOrNull()?.status == "Confirmed on chain"
            }
            val uninvolved = devices.first { it.index == 2 }
            val withoutApproval = WalletPayments(uninvolved, scanner, light)
            assertEquals("On chain · approval unverified",
                withoutApproval.items(uninvolved.records(), wallet).single().status)
            verifyZecMove(ordered, checkNotNull(publicZec), wallet, scanner, light, fixture, client)
            verifyPublicZecSend(ordered, publicZec, wallet, scanner, light, fixture, client)
            verifyPublicSolana(ordered, wallet, fixture, client)
        } finally {
            scanner.close()
            devices.forEach { it.relay.close() }
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            aliases.forEach { alias ->
                store.deleteEntry(alias)
                context.noBackupFilesDir.resolve("$alias.sealed").delete()
            }
        }
    }

    private suspend fun verifyOneApproval(devices: List<SharedWallet>, wallet: JSONObject, scanner: ChainScan,
        light: LightWallet, fixture: HttpUrl, client: OkHttpClient) {
        val proposer = devices.first()
        val signer = devices.last()
        val rules = proposer.rules
        val controllers = devices.associateWith { WalletPayments(it, scanner, light) }
        val origin = controllers.getValue(proposer)
        val approver = controllers.getValue(signer)
        request(fixture, client, "fund", wallet.getString("orchard_fvk"))
        assertEquals(1_000_000L, scanner.sync(wallet).getLong("spendable"))
        val recipient = RustEngine.document("accountNew", rules.network.wire).getString("address")
        val draft = origin.prepare(listOf(PaymentRecipient(recipient, 100_000)), proposer.records(), wallet)
        origin.request(draft, proposer.records(), wallet)
        eventually("the isolated Zcash approval request") { approver.items(signer.records(), wallet).singleOrNull()?.canApprove == true }
        approver.approve(draft.review, signer.records(), wallet)
        eventually("Zcash signing with one approval") {
            controllers.forEach { (device, controller) -> controller.advance(device.records(), wallet) }
            approver.items(signer.records(), wallet).singleOrNull()?.canBuildProof == true
        }
        if (proposer !== signer) assertFalse(origin.items(proposer.records(), wallet).single().canBuildProof)
        approver.proveAndSubmitForFixture(signer, draft.review, wallet)
        scanner.sync(wallet)
        assertTrue(scanner.confirmed(draft.review.txid))
        eventually("the confirmed Zcash receipt") { approver.items(signer.records(), wallet).singleOrNull()?.status == "Confirmed on chain" }
        if (rules.network == WalletNetwork.Mainnet) {
            val public = setUpPublicSolana(devices, fixture, client)
            verifyOnePublicSolanaApproval(devices, public, fixture, client)
        } else {
            verifyOneApprovalPrivateDeposit(devices, fixture, client)
        }
        val mode = if (rules.network == WalletNetwork.Mainnet) SolanaSetupMode.Public else SolanaSetupMode.PrivateDevnet
        val feeAddresses = devices.map { device ->
            solanaDeviceFeeKey(device.local.getJSONObject(mode.storage)).getString("public")
        }
        assertEquals(devices.size, feeAddresses.toSet().size)
        val backupPhrase = "Synthetic single approval recovery"
        val file = RecoveryFile.export(signer, wallet, backupPhrase)
        val restored = RecoveryFile.read(file.content, backupPhrase)
        val recovered = restored.bind(signer.records(), rules)
        assertEquals(signer.index, restored.seat)
        assertEquals(wallet.getString("address"), recovered.wallet.getString("address"))
        assertEquals(feeAddresses.last(), solanaDeviceFeeKey(recovered.local.getJSONObject(mode.storage)).getString("public"))
    }

    private suspend fun verifyOneApprovalPrivateDeposit(devices: List<SharedWallet>, fixture: HttpUrl, client: OkHttpClient) {
        val mode = SolanaSetupMode.PrivateDevnet
        val first = devices.first()
        val solana = devices.associateWith { SolanaSetup(it, mode) }
        solana.getValue(first).enable(first.records())
        eventually { devices.all { it.records().read("solstart/1", 1)?.text("cluster") == mode.label } }
        devices.drop(1).forEach { solana.getValue(it).enable(it.records()) }
        var addresses = emptyList<PrivateSolanaIdentity>()
        eventually("the verified private Solana address") {
            addresses = solana.mapNotNull { (device, setup) -> setup.advance(device.records()).privateIdentity }
            addresses.size == devices.size
        }
        assertEquals(1, addresses.map { it.address }.distinct().size)
        val identity = addresses.first()
        val material = first.local.getJSONObject(mode.storage)
        request(fixture, client, "solana-scan-wallet", doc("seed" to material.getString("solSeed"),
            "group" to material.getString("groupKey"), "label" to mode.label).toString())
        request(fixture, client, "solana-scan-mode", "funded")
        request(fixture, client, "solana-deposit-bind", doc("seed" to material.getString("solSeed"),
            "group" to material.getString("groupKey"), "label" to mode.label,
            "fee" to solanaDeviceFeeKey(material).getString("public"), "amount" to 500_000_000, "held" to 0).toString())
        fun url(path: String) = fixture.newBuilder().addPathSegment(path).build()
        val history = PrivateSolanaHistory(client, url("solana-scan-chain"), indexer = url("solana-scan-indexer"))
        val controller = PrivateSolanaDeposits(first, identity, PublicSolanaRpc(client, url("solana-deposit-rpc")), history)
        val draft = controller.prepare("0.5")
        request(fixture, client, "solana-deposit-mode", "accepted")
        val receipt = controller.send(draft)
        assertEquals(SolanaDepositStatus.Submitted, receipt.status)
        request(fixture, client, "solana-deposit-mode", "finalized")
        assertEquals(SolanaDepositStatus.Confirmed, controller.check(receipt.txId).status)
    }

    private suspend fun verifyOnePublicSolanaApproval(devices: List<SharedWallet>, public: PublicSolanaIdentity,
        fixture: HttpUrl, client: OkHttpClient) {
        val first = devices.first()
        val last = devices.last()
        val keys = verifiedSolanaKeys(first.local.getJSONObject("publicSolana"), 1, first.rules, first.records())
        val nonce = SolanaEngine.call("publicNonceAddress", keys.feeKey, 0)
        val rpc = PublicSolanaRpc(client, fixture.newBuilder().addPathSegment("solana").build())
        val origin = PublicSolanaPayments(first, rpc)
        val approver = if (last == first) origin else PublicSolanaPayments(last, rpc)
        request(fixture, client, "solana-wallet", doc("group" to public.address, "payer" to public.feeAddress,
            "payerKey" to keys.feeKey, "nonce" to nonce, "usdc" to public.usdcAddress).toString())
        request(fixture, client, "solana-operation", doc("kind" to SolanaPaymentKind.CreateNonce.wire).toString())
        assertEquals("Confirmed on chain", origin.sendAccount(origin.prepareAccount(SolanaPaymentKind.CreateNonce)).status)
        request(fixture, client, "solana-operation", doc("kind" to SolanaPaymentKind.Sol.wire).toString())
        val recipient = SolanaEngine.call("addressFromKey", SeatSigner.generate().first)
        val draft = origin.prepare(SolanaPaymentInput(SolanaPaymentKind.Sol, recipient, "0.01"))
        origin.publish(draft)
        eventually("the public SOL approval request") { approver.rows().singleOrNull { it.id == draft.id }?.needsApproval == true }
        approver.approve(approver.review(draft.id))
        eventually("the single published public SOL approval") {
            origin.rows().singleOrNull { it.id == draft.id }?.approvals == 1
        }
        eventually("the confirmed public SOL receipt") {
            origin.progressPayments()
            if (last !== first) approver.progressPayments()
            origin.rows().singleOrNull { it.id == draft.id }?.status == "Confirmed on chain"
        }
        assertEquals("2", request(fixture, client, "solana-count"))
    }

    private suspend fun verifyIncomingPreview(
        group: String, wallet: JSONObject, scanner: ChainScan, network: WalletNetwork, fixture: HttpUrl, client: OkHttpClient,
    ) {
        assertEquals(0L, scanner.sync(wallet).getLong("spendable"))
        val snapshot = RustEngine.call("walletSnapshot", group)
        request(fixture, client, "fund", wallet.getString("orchard_fvk"))
        val ufvk = wallet.getString("ufvk")
        val candidates = scanner.mempool(ufvk, network)
        val pending = unminedZcashReceipts(group, candidates).single()
        assertEquals(1_000_000L, pending.amount)
        val other = RustEngine.document("accountNew", network.wire).getString("ufvk")
        assertTrue(scanner.mempool(other, network).isEmpty())
        assertTrue("Reading the preview must leave the saved chain scan untouched",
            snapshot == RustEngine.call("walletSnapshot", group))
        assertTrue(scanner.received(network).isEmpty())
        assertEquals(0L, RustEngine.document("walletBalance", group).getLong("spendable"))

        request(fixture, client, "mempool-mine", "")
        assertEquals(1_000_000L, scanner.sync(wallet).getLong("spendable"))
        val received = scanner.received(network).single()
        assertEquals(pending.txId, received.txid)
        assertTrue(received.confirmed)
        assertTrue(unminedZcashReceipts(group, scanner.mempool(ufvk, network)).isEmpty())
        val replay = candidates.single().copyDoc().put("txid", "ab".repeat(32))
        assertTrue(unminedZcashReceipts(group, listOf(replay)).isEmpty())
    }

    private suspend fun verifyRecoveryChecks(
        devices: List<SharedWallet>, wallet: JSONObject, fixture: HttpUrl, client: OkHttpClient,
    ) {
        val (first, second) = devices
        val security = WalletSecurity(first, wallet)
        val peer = WalletSecurity(second, wallet)
        val passphrase = "Synthetic recovery file check"
        val initial = security.read(first.records())
        assertTrue(initial.rosterKnown)
        assertEquals(BackupProgress.Missing, initial.local[BackupChain.Zcash])
        assertEquals(2, initial.remaining(setOf(2)))
        assertEquals(1, initial.remaining(setOf(2, 3)))
        val incomplete = WalletRecords(first.group, first.relay.snapshot() - "verify/2", first.pins, first.rules.seats)
        assertFalse(security.read(incomplete).rosterKnown)
        assertEquals(null, security.read(incomplete).remaining(emptySet()))
        val export = RecoveryFile.export(first, wallet, passphrase)
        assertEquals(BackupProgress.Missing, security.read(first.records()).local[BackupChain.Zcash])
        security.record(checkNotNull(export.evidence), checked = false)
        assertEquals(BackupProgress.Saved, security.read(first.records()).local[BackupChain.Zcash])
        security.report(first.records())
        eventually {
            peer.read(second.records()).signers.first().report?.get(BackupChain.Zcash) == BackupProgress.Saved
        }
        val before = first.local.toString()
        assertThrows(WalletFlowError::class.java) { RecoveryFile.open(export.content, "Wrong synthetic passphrase") }
        val opened = RecoveryFile.open(export.content, passphrase)
        assertThrows(IllegalArgumentException::class.java) { checkSavedRecovery(second, wallet, opened, client) }
        val modified = opened.copyDoc().put("threshold", 3)
        assertThrows(IllegalArgumentException::class.java) { checkSavedRecovery(first, wallet, modified, client) }
        val verified = checkSavedRecovery(first, wallet, opened, client)
        assertTrue(first.local.toString() == before)
        val share = first.local.getJSONObject("keyPackage").toString()
        security.record(verified, checked = true)
        assertTrue(first.local.getJSONObject("keyPackage").toString() == share)
        assertEquals(BackupProgress.Checked, security.read(first.records()).local[BackupChain.Zcash])
        security.report(first.records())
        eventually {
            peer.read(second.records()).signers.first().report?.get(BackupChain.Zcash) == BackupProgress.Checked
        }
        val report = checkNotNull(second.records().read("setupstatus/1", 1))
        val publicKey = first.pins.getString("1")
        assertEquals("verified", request(fixture, client, "verify-backup-report",
            doc("group" to first.group, "signingKey" to publicKey, "report" to report).toString()))
        assertTrue(first.records().paymentIds().isEmpty())
    }

    private suspend fun verifyTrackedRequests(
        devices: List<SharedWallet>, wallet: JSONObject, scanner: ChainScan, light: LightWallet,
        fixture: HttpUrl, client: OkHttpClient,
    ) {
        val (sender, cosigner) = devices
        val first = WalletPayments(sender, scanner, light)
        val second = WalletPayments(cosigner, scanner, light)
        val address = wallet.getString("address")
        val saved = TrackedZcashRequest("ef".repeat(16), WalletNetwork.Mainnet, address, 150_000)
        val tracker = TrackedRequests(sender)
        tracker.save(saved, address, sender.records())
        val reader = TrackedRequests(cosigner)
        eventually { reader.read(cosigner.records(), address).requests == listOf(saved) }
        tracker.save(saved, address, sender.records())
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { tracker.save(saved.copy(amount = 150_001), address, sender.records()) }
        }
        val fromAndroid = reader.read(cosigner.records(), address)
        val receiver = RustEngine.document("accountNew", "mainnet")
        val fromWeb = JSONObject(request(fixture, client, "tracked-request",
            doc("record" to cosigner.records().paymentRequest(saved.id), "link" to saved.link(fromAndroid.origin),
                "walletId" to sender.group, "payeeAddress" to receiver.getString("address")).toString()))
        val payment = TrackedZcashRequest.fromLink(fromWeb.getString("link"))
        assertEquals(fromWeb.getString("proposalId"), payment.proposalId(sender.group))
        assertThrows(IllegalArgumentException::class.java) { first.prepareTrackedRequest(saved, sender.records(), wallet) }
        assertEquals(null, first.existingTrackedRequest(payment, sender.records(), wallet))
        val draft = first.prepareTrackedRequest(payment, sender.records(), wallet)
        val alternate = second.prepareTrackedRequest(payment, cosigner.records(), wallet)
        assertEquals(payment.proposalId(sender.group), draft.review.id)
        assertEquals(listOf(payment.recipient), draft.review.recipients)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { first.publishTrackedRequest(draft.copy(trackedRequest = payment.copy(amount = payment.amount + 1)), wallet) }
        }
        assertTrue(sender.records().paymentIds().isEmpty())
        val receiverScan = ChainScan(randomBytes(10).hex(), light)
        val receiverWallet = doc("ufvk" to receiver.getString("ufvk"), "birthday" to scanner.tip)
        try {
            receiverScan.sync(receiverWallet)
            assertEquals(TrackedRequestStatus.Unpaid,
                payment.settlement(receiverScan.received(WalletNetwork.Mainnet), receiverScan.isCurrent()).status)
            assertEquals(draft.review.id, first.publishTrackedRequest(draft, wallet))
            eventually { second.existingTrackedRequest(payment, cosigner.records(), wallet)?.review == draft.review }
            assertEquals(draft.review.id, second.publishTrackedRequest(alternate, wallet))
            eventually { sender.records().paymentIds() == listOf(draft.review.id) }
            first.approve(draft.review, sender.records(), wallet)
            second.approve(draft.review, cosigner.records(), wallet)
            eventually {
                first.advance(sender.records(), wallet)
                second.advance(cosigner.records(), wallet)
                first.items(sender.records(), wallet).singleOrNull()?.canBuildProof == true
            }
            first.proveAndSubmitForFixture(sender, draft.review, wallet)
            scanner.sync(wallet)
            receiverScan.sync(receiverWallet)
            val pending = receiverScan.received(WalletNetwork.Mainnet)
            assertEquals(TrackedRequestStatus.MemoPending, payment.settlement(pending, receiverScan.isCurrent()).status)
            assertFalse(receiverScan.readIncomingMemos(pending, setOf(payment.amount + 1)))
            assertFalse(receiverScan.readIncomingMemos(pending, shouldContinue = { false }))
            assertTrue(receiverScan.readIncomingMemos(pending))
            val settled = payment.settlement(receiverScan.received(WalletNetwork.Mainnet), receiverScan.isCurrent())
            assertEquals(TrackedRequestStatus.Paid, settled.status)
            assertEquals(draft.review.txid, settled.txId)
            verifyNetworkMessageReader(receiver.getString("seed"), receiverWallet.getLong("birthday"),
                light, payment.memo, fixture, client)
            verifyWalletDiscussionInbox(sender, cosigner, draft.review.id, client)
        } finally {
            receiverScan.close()
        }
    }

    private suspend fun verifyNetworkMessageReader(
        seed: String, birthday: Long, light: LightWallet, memo: String, fixture: HttpUrl, client: OkHttpClient,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-example-memo-reader-" + randomBytes(8).hex()
        val account = NetworkMessages(WalletLibrary(WalletVault(context, alias))) { light }
        try {
            account.restore(doc("kind" to "personal", "version" to 1, "network" to "mainnet",
                "seed" to seed, "birthday" to birthday, "contacts" to org.json.JSONArray()))
            eventually {
                val synced = account.refresh { true }
                assertTrue(synced.inbox.isEmpty())
                synced.scan == "Up to date"
            }
            account.setMemoReading(true)
            assertTrue(account.refresh { false }.inbox.isEmpty())
            val received = account.refresh { true }.inbox.single()
            assertEquals(0L, received.index)
            assertEquals(memo, received.text)
            if (InstrumentationRegistry.getArguments().getString("syntheticNetworkMessageSending") == "1") {
                verifyNetworkMessageSend(account, light, fixture, client)
            }
        } finally {
            account.close()
            java.io.File(context.noBackupFilesDir, "$alias.sealed").delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }

    private suspend fun verifyNetworkMessageSend(account: NetworkMessages, light: LightWallet,
        fixture: HttpUrl, client: OkHttpClient) {
        val sender = checkNotNull(account.open())
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-example-network-recipient-" + randomBytes(8).hex()
        val recipient = NetworkMessages(WalletLibrary(WalletVault(context, alias))) { light }
        try {
            val peer = NetworkMessageAccount.create(WalletNetwork.Mainnet, light.height())
            val reply = peer.replyAddress(7)
            val contact = NetworkMessageContact("Example sender", sender.publicAddress, 7)
            recipient.restore(peer.backup().put("contacts", org.json.JSONArray().put(contact.encode())))
            recipient.setMemoReading(true)
            val saved = account.addContact("Example recipient", reply)
            assertEquals(1L, saved.contact.index)
            assertFalse(checkNotNull(account.open()).backupSaved)
            val text = "Synthetic multipart network message with no transfer value. ".repeat(18).trim()
            val review = account.prepareMessage(saved.contact.index, text)
            assertEquals(reply, review.contact.address)
            assertEquals(3, review.parts)
            assertEquals(20_000L, review.fee)
            assertThrows(WalletFlowError::class.java) { account.sendMessage(review.copy(text = "Changed message")) }
            assertEquals(NetworkMessageDelivery.Unverified, account.sendMessage(review))

            account.close()
            assertEquals(NetworkMessageDelivery.Unverified, checkNotNull(account.open()).sent.single().delivery)
            assertThrows(IllegalArgumentException::class.java) { account.prepareMessage(saved.contact.index, text) }
            assertEquals("mined", request(fixture, client, "mine-network-message", ""))
            eventually { account.refresh { false }.sent.single().delivery == NetworkMessageDelivery.Included }
            eventually { recipient.refresh { true }.inbox.any { it.text == text && it.index == 7L } }
            val got = checkNotNull(recipient.open()).inbox.single { it.text == text }
            assertEquals(checkNotNull(account.open()).sent.single().message.txId, got.txId)
            assertEquals(0L, checkNotNull(recipient.open()).spendable)
        } finally {
            recipient.close()
            java.io.File(context.noBackupFilesDir, "$alias.sealed").delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }

    private suspend fun verifyWalletDiscussionInbox(
        sender: SharedWallet, cosigner: SharedWallet, payment: String, client: OkHttpClient,
    ) {
        val relay = sender.relayAddress.toHttpUrl()
        val writer = WalletMessages(sender, client, relay, "")
        val mailbox = SavedWalletMailbox(cosigner, client, relay)
        val marks = mutableMapOf<String, JSONObject>()
        val inbox = MessageInbox(marks::get) { room, state -> marks[room] = state }
        try {
            writer.send("wallet", "Synthetic conversation history", sender.records())
            eventually { mailbox.read()?.items?.any(WalletMessage::incoming) == true }
            val seed = checkNotNull(mailbox.read()).inbox(cosigner.group)
            assertEquals(InboxChange(emptyMap(), false), inbox.observe(seed, null))
            val thread = "pay:$payment"
            writer.send(thread, "Synthetic payment discussion", sender.records())
            writer.send("pay:" + "a1".repeat(10), "Synthetic unknown payment", sender.records())
            eventually { mailbox.read()?.items?.any { it.thread == thread } == true }
            val updated = checkNotNull(mailbox.read()).inbox(cosigner.group)
            assertEquals(setOf("wallet", thread), updated.threads.keys)
            assertEquals(InboxChange(mapOf(thread to 1), true), inbox.observe(updated, null))
            assertEquals(InboxChange(emptyMap(), false), inbox.observe(updated, thread))
        } finally {
            writer.close()
            mailbox.close()
        }
    }

    private suspend fun verifyZecSwapFunding(
        devices: List<SharedWallet>, wallet: JSONObject, scanner: ChainScan, light: LightWallet,
        fixture: HttpUrl, client: OkHttpClient,
    ) {
        val identities = devices.map(::PublicZec)
        var refund: PublicZecIdentity? = null
        eventually {
            val checked = identities.zip(devices).map { (model, device) -> model.advance(device.records()).identity }
            refund = checked.first()
            checked.all { it != null && it == refund }
        }
        val fixtureInfo = JSONObject(request(fixture, client, "swap-live-info"))
        val addresses = LiveSwapAddresses(LiveSwapRoute.ZecToSol,
            fixtureInfo.getJSONObject("recipients").getString("sol"), checkNotNull(refund).address, "Public Zcash refund address")
        val gateway = devices.first().relay.swapQuotes()
        val provider = LiveSwapQuotes(gateway, NearSwapSignature(fixtureInfo.getString("publicKey")))
        val funding = ZecSwapFunding(WalletNetwork.Mainnet, provider, { addresses })
        val (sender, cosigner) = devices
        val first = WalletPayments(sender, scanner, light, funding)
        val second = WalletPayments(cosigner, scanner, light, funding)
        fun mode(value: String) { request(fixture, client, "swap-live-mode", value) }
        mode("ready")
        val quote = provider.open(LiveSwapRequest(SwapQuoteInput(SwapAsset.Zec, SwapAsset.Sol, "0.001", 50).validated(),
            addresses))
        val draft = first.prepareSwap(quote, sender.records(), wallet)
        val terms = checkNotNull(draft.swapTerms)
        assertTrue(terms.matches(quote))
        val expired = ZecSwapFunding(WalletNetwork.Mainnet, provider, { addresses }, { quote.cutoff.minusSeconds(1_799) })
        assertTrue(expired.problem(draft.review)?.contains("30 minutes") == true)
        mode("status-substituted")
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { first.request(draft, sender.records(), wallet) }
        }
        assertTrue(first.items(sender.records(), wallet).isEmpty())
        mode("ready")
        first.request(draft, sender.records(), wallet)
        eventually { second.items(cosigner.records(), wallet).singleOrNull()?.canApprove == true }
        assertEquals(terms, second.checkSwap(draft.review))
        mode("status-wrong-payout")
        assertThrows(WalletFlowError::class.java) {
            runBlocking { second.approve(draft.review, cosigner.records(), wallet, terms) }
        }
        assertFalse(cosigner.local.optJSONObject("approvals")?.has(draft.review.id) == true)
        mode("ready")
        first.approve(draft.review, sender.records(), wallet, terms)
        first.advance(sender.records(), wallet)
        assertFalse(first.items(sender.records(), wallet).single().canBuildProof)
        second.approve(draft.review, cosigner.records(), wallet, terms)
        eventually {
            first.advance(sender.records(), wallet)
            second.advance(cosigner.records(), wallet)
            first.items(sender.records(), wallet).single().canBuildProof
        }
        mode("paid")
        assertThrows(WalletFlowError::class.java) { runBlocking { first.proveAndSubmitForFixture(sender, draft.review, wallet, terms) } }
        assertFalse(JSONObject(request(fixture, client, "status")).getBoolean("submission"))
        mode("ready")
        first.proveAndSubmitForFixture(sender, draft.review, wallet, terms)
        assertTrue(JSONObject(request(fixture, client, "status")).getBoolean("submission"))
        scanner.sync(wallet)
        assertTrue(scanner.confirmed(draft.review.txid))
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { first.prepareSwap(quote, sender.records(), wallet) }
        }
        request(fixture, client, "swap-live-attach",
            doc("address" to quote.deposit, "txId" to draft.review.txid).toString())
        mode("paid")
        val progress = provider.status(quote)
        val rpc = PublicSolanaRpc(client, checkNotNull(fixture.resolve("/swap-payout-rpc")))
        fun rpcMode(value: String) { request(fixture, client, "swap-payout-mode", value) }
        fun payout() = verifyZecSwapPayout(quote, progress, draft.review, scanner::confirmed, rpc)
        assertEquals(null, verifyZecSwapPayout(quote, progress, draft.review, { false }, rpc))
        assertEquals(null, verifyZecSwapPayout(quote, progress.copy(originTxs = listOf("bc".repeat(32))),
            draft.review, scanner::confirmed, rpc))
        rpcMode("wrong-network")
        assertThrows(IllegalArgumentException::class.java) { payout() }
        rpcMode("wrong-signature")
        assertThrows(IllegalArgumentException::class.java) { payout() }
        rpcMode("lagged")
        assertEquals(null, payout())
        rpcMode("wrong-recipient")
        assertEquals(null, payout())
        rpcMode("below-minimum")
        assertEquals("22000000", payout()?.lamports?.toString())
        rpcMode("ready")
        val delivered = checkNotNull(payout())
        assertEquals("132000000", delivered.lamports.toString())
        assertEquals(listOf(900L, 901L), delivered.credits.map { it.slot })
        val journal = LiveSwapJournal(sender, provider)
        journal.save(quote)
        journal.update(quote, progress)
        journal.savePayout(quote, delivered)
        assertEquals(delivered, journal.records().single().zecPayout)
    }

    private suspend fun verifyZcashNamePayment(devices: List<SharedWallet>, wallet: JSONObject,
        scanner: ChainScan, light: LightWallet, fixture: HttpUrl, client: OkHttpClient,
    ) {
        val source = devices[0]
        val signer = devices[1]
        val sender = WalletPayments(source, scanner, light, names = ZcashNames(client, fixture) {})
        val approver = WalletPayments(signer, scanner, light, names = ZcashNames(client, fixture) {})
        val recipient = RustEngine.document("accountNew", "testnet")
        val address = recipient.getString("address")
        val changed = RustEngine.document("accountNew", "testnet").getString("address")
        val name = "exampletest"
        val input = PaymentRecipient(" ExampleTest.ZEC ", 75_000, "Synthetic name payment")
        val target = input.copy(to = address, name = name)
        val receiver = ChainScan(randomBytes(10).hex(), light)
        val receiverWallet = doc("ufvk" to recipient.getString("ufvk"), "birthday" to scanner.tip)
        fun registry(destination: String, height: Long = scanner.tip, duplicate: Boolean = false) {
            val entry = doc("name" to name, "address" to destination, "height" to height,
                "last_action" to "update", "txid" to "1".repeat(64), "expires_at" to "none")
            val entries = if (duplicate) listOf(entry, entry) else listOf(entry)
            request(fixture, client, "test-name-registry", doc("height" to height, "names" to
                org.json.JSONArray(entries)).toString())
        }
        try {
            receiver.sync(receiverWallet)
            registry(address, height = scanner.tip - 11)
            assertThrows(WalletFlowError::class.java) { sender.prepare(listOf(target), source.records(), wallet) }
            registry(address, duplicate = true)
            assertThrows(WalletFlowError::class.java) { sender.prepare(listOf(target), source.records(), wallet) }
            registry(address)
            val namePreview = sender.previewNames(setOf(name), wallet.getString("address"), scanner.tip, retry = false)
            assertEquals(address, (namePreview.getValue(name) as ZcashNamePreview.Resolved).address)
            registry(changed)
            assertThrows(IllegalArgumentException::class.java) { sender.prepare(listOf(target), source.records(), wallet) }
            val moved = sender.previewNames(setOf(name), wallet.getString("address"), scanner.tip, retry = false)
            assertEquals(changed, (moved.getValue(name) as ZcashNamePreview.Resolved).address)
            registry(address)
            val draft = sender.prepare(listOf(target), source.records(), wallet)
            assertEquals(target, draft.review.recipients.single())
            assertTrue(draft.recipientNameNotices.getValue(name).contains("less than a day ago"))
            registry(changed)
            assertTrue(runCatching { sender.request(draft, source.records(), wallet) }.isFailure)
            assertTrue(sender.items(source.records(), wallet).isEmpty())
            registry(address)
            sender.request(draft, source.records(), wallet)
            eventually("The approving device reads the exact name payment") {
                approver.items(signer.records(), wallet).singleOrNull()?.review == draft.review
            }
            registry(changed)
            assertTrue(runCatching { approver.approve(draft.review, signer.records(), wallet) }.isFailure)
            assertFalse(signer.local.optJSONObject("approvals")?.has(draft.review.id) == true)
            registry(address)
            sender.approve(draft.review, source.records(), wallet)
            approver.approve(draft.review, signer.records(), wallet)
            eventually("Two Android devices approve the name payment") {
                sender.advance(source.records(), wallet)
                approver.advance(signer.records(), wallet)
                sender.items(source.records(), wallet).single().canBuildProof
            }
            sender.proveAndSubmitForFixture(source, draft.review, wallet)
            eventually("The Testnet name recipient confirms the exact transaction") {
                receiver.sync(receiverWallet)
                receiver.received(WalletNetwork.Testnet).any { it.txid == draft.review.txid && it.confirmed }
            }
            val receipt = receiver.received(WalletNetwork.Testnet).single { it.txid == draft.review.txid }
            assertTrue(receipt.confirmed)
            assertEquals(input.amount, receipt.amount)
        } finally {
            receiver.close()
        }
    }

    private suspend fun verifyPriorityZecRenewal(devices: List<SharedWallet>, wallet: JSONObject,
        scanner: ChainScan, light: LightWallet, fixture: HttpUrl, client: OkHttpClient,
    ) {
        val source = devices.first()
        val cosigner = devices.last()
        var reviewTime = 1_000L
        val sender = WalletPayments(source, scanner, light, reviewClock = { reviewTime })
        val approver = WalletPayments(cosigner, scanner, light)
        val recipient = RustEngine.document("accountNew", "mainnet").getString("address")
        val payees = listOf(PaymentRecipient(recipient, 400_000, "Synthetic delivery memo"))
        val note = "Synthetic wallet note"
        fun pczt(draft: PaymentDraft) = JSONObject(draft.proposal).getString("pczt")
        suspend fun authorize(draft: PaymentDraft) {
            sender.request(draft, source.records(), wallet)
            eventually { approver.items(cosigner.records(), wallet).any { it.review == draft.review && it.canApprove } }
            sender.approve(draft.review, source.records(), wallet)
            eventually("One of two approvals in a three-device wallet") {
                sender.advance(source.records(), wallet)
                sender.items(source.records(), wallet).single { it.review.id == draft.review.id }.approvalProgress ==
                    ZecApprovalProgress(1, 2)
            }
            approver.approve(draft.review, cosigner.records(), wallet)
            val id = draft.review.id
            fun current(records: WalletRecords = source.records()) =
                sender.items(records, wallet).single { it.review.id == id }
            val checkedSource = ZecApprovalDevice(source.index, source.records().seat(source.index)?.text("name"))
            val checkedCosigner = ZecApprovalDevice(cosigner.index, source.records().seat(cosigner.index)?.text("name"))
            assertTrue(!checkedSource.name.isNullOrBlank() && !checkedCosigner.name.isNullOrBlank())
            eventually("both approvals arrive before the proposer creates the signing package") {
                approver.advance(cosigner.records(), wallet)
                current().signatureProgress == ZecSignatureProgress.Preparing(checkedSource)
            }
            assertFalse(current().canBuildProof)
            sender.advance(source.records(), wallet)
            eventually("the verified package selects exactly the two approving devices") {
                current().signatureProgress == ZecSignatureProgress.Collecting(0, 2, listOf(checkedSource, checkedCosigner))
            }
            val path = "sessions/$id"
            val snapshot = source.relay.snapshot()
            val unsigned = snapshot.getValue(path).copyDoc().apply { remove("packageSig") }
            val tampered = WalletRecords(source.group, snapshot + (path to unsigned), source.pins, source.rules.seats)
            assertEquals(ZecSignatureProgress.Unverified, current(tampered).signatureProgress)
            assertFalse(current(tampered).canBuildProof)

            sender.advance(source.records(), wallet)
            eventually("one signature arrives while the selected cosigner is still needed") {
                current().signatureProgress == ZecSignatureProgress.Collecting(1, 2, listOf(checkedCosigner))
            }
            assertFalse(current().canBuildProof)
            eventually("fresh approvals and signatures") {
                sender.advance(source.records(), wallet)
                approver.advance(cosigner.records(), wallet)
                current().canBuildProof
            }
            val complete = ZecSignatureProgress.Collecting(2, 2, emptyList())
            assertEquals(complete, current().signatureProgress)
            val observer = devices[1]
            val spectator = WalletPayments(observer, scanner, light)
            val item = spectator.items(source.records(), wallet).single { it.review.id == id }
            assertEquals(complete, item.signatureProgress)
            assertEquals(zecAwaitingSender, item.status)
            assertFalse(item.canBuildProof)
        }
        val stale = sender.prepare(payees, source.records(), wallet, note, priority = true)
        reviewTime += zecSendReviewLifetime
        assertTrue(runCatching { sender.request(stale, source.records(), wallet) }
            .exceptionOrNull() is ZecSendReviewExpired)
        assertFalse(source.records().hasSignedPaymentProposal(stale.review.id))
        assertNull(source.local.optJSONObject("localZecProposals")?.text(stale.review.id))

        source.saveLocal("localZecProposals" to doc(stale.review.id to stale.review.sighash))
        assertTrue(runCatching { sender.request(stale, source.records(), wallet) }
            .exceptionOrNull() is WalletFlowError)
        assertFalse(source.records().hasSignedPaymentProposal(stale.review.id))

        val original = sender.prepare(payees, source.records(), wallet, note, priority = true)
        assertEquals(100_000L, original.review.fee)
        assertEquals(10_000L, original.review.standardFee)
        reviewTime += zecSendReviewLifetime - 1L
        authorize(original)
        reviewTime++
        sender.request(original, source.records(), wallet)
        assertEquals(original.review.id, sender.items(source.records(), wallet).single().review.id)
        assertFalse(sender.items(source.records(), wallet).single().canProposeAgain)
        val early = runCatching { scanner.spend(JSONObject(original.proposal).getJSONArray("payees"), true, pczt(original)) }
        assertTrue(early.exceptionOrNull()?.message?.contains("expiry") == true)

        request(fixture, client, "expire-zec-payment",
            doc("height" to original.review.expiry + 3L, "fvk" to wallet.getString("orchard_fvk")).toString())
        assertEquals(2_500_000L, scanner.sync(wallet, batches = 64).getLong("spendable"))
        val expired = sender.items(source.records(), wallet).single()
        assertEquals("Expired", expired.status)
        assertTrue(expired.canProposeAgain)

        val ordinary = sender.prepare(payees, source.records(), wallet, note, priority = true)
        assertFalse(scanner.retainsSpendInputs(pczt(original), pczt(ordinary)))
        val renewal = ZecRenewal(original.review, ZecRenewalMode.SameInputs)
        val wrongInputs = ordinary.copy(renewal = renewal)
        assertTrue(runCatching { sender.request(wrongInputs, source.records(), wallet) }
            .exceptionOrNull()?.message?.contains("original payment") == true)

        val renewed = sender.prepare(expired.review.recipients, source.records(), wallet, expired.walletNote.orEmpty(),
            priority = true, renewal = renewal)
        assertTrue(scanner.retainsSpendInputs(pczt(original), pczt(renewed)))
        assertTrue(renewed.review.txid != original.review.txid)
        assertTrue(renewed.review.expiry > original.review.expiry)
        assertEquals(payees, renewed.review.recipients)
        assertEquals(note, renewed.walletNote)
        assertEquals(original.review.fee, renewed.review.fee)
        authorize(renewed)
        val review = renewed.review
        val unexpectedProof = ZecFinishStep.Send("0".repeat(64))
        fun submissions() = request(fixture, client, "payment-attempts").toInt()
        assertTrue(runCatching { sender.submit(review, unexpectedProof, wallet) }.isFailure)
        assertEquals(0, submissions())
        approver.buildProof(review, wallet)
        val proof = sender.awaitZecProof(source, review, wallet)
        val part = checkNotNull(source.records().part(review.id, PaymentPart.Final))
        assertEquals(cosigner.index.toLong(), part.whole("finalBy"))
        assertEquals(zecProofReady, sender.items(source.records(), wallet).single { it.review == review }.status)
        assertFalse(source.local.optJSONObject("submissions")?.has(review.id) == true)
        assertNull(source.records().part(review.id, PaymentPart.Sent))
        assertEquals(0, submissions())
        val finished = part.getJSONObject("final")
        val changed = finished.copyDoc().put("tx_hex", "00")
        cosigner.writePart(review.id, PaymentPart.Final, doc("final" to changed), "complete")
        eventually("the sender checks the substituted final record") {
            source.records().part(review.id, PaymentPart.Final)?.optJSONObject("final")?.text("tx_hex") == "00"
        }
        assertTrue(runCatching { sender.submit(review, proof, wallet) }.isFailure)
        assertEquals(0, submissions())
        cosigner.writePart(review.id, PaymentPart.Final, doc("final" to finished), "complete")
        assertEquals(proof, sender.awaitZecProof(source, review, wallet))
        sender.submit(review, proof, wallet)
        assertEquals(1, submissions())
        assertEquals(2_000_000L, scanner.sync(wallet).getLong("spendable"))
        assertTrue(scanner.confirmed(renewed.review.txid))
        assertFalse(scanner.confirmed(original.review.txid))
    }

    private suspend fun verifyZecSendHold(devices: List<SharedWallet>, wallet: JSONObject,
        scanner: ChainScan, light: LightWallet, fixture: HttpUrl, client: OkHttpClient, verifyRecovery: Boolean,
    ) {
        val source = devices.first()
        val cosigner = devices.last()
        val sender = WalletPayments(source, scanner, light)
        val approver = WalletPayments(cosigner, scanner, light)
        val recipient = RustEngine.document("accountNew", "mainnet").getString("address")
        val payees = listOf(PaymentRecipient(recipient, 250_000))
        val draft = sender.prepare(payees, source.records(), wallet)
        val otherPayees = listOf(PaymentRecipient(recipient, 275_000))
        val changed = if (verifyRecovery) sender.prepare(otherPayees, source.records(), wallet) else null
        val review = draft.review
        val id = review.id
        val path = "sessions/$id"
        sender.request(draft, source.records(), wallet)
        sender.approve(review, source.records(), wallet)
        eventually("the first approval commitment") {
            sender.advance(source.records(), wallet)
            source.records().read("$path/commits/${source.index}", source.index) != null
        }
        val open = source.relay.snapshot()
        if (changed != null) verifyChangedZecProposal(source, sender, wallet, open, draft, changed)
        val hold = sender.sendHolds(source.records(), wallet).single()
        assertEquals(ZecSendHold(id, review.expiry + 3L), hold)
        val missing = WalletRecords(source.group, open - path, source.pins, source.rules.seats)
        assertEquals(hold, sender.sendHolds(missing, wallet).single())
        assertTrue(runCatching { sender.prepare(payees, missing, wallet) }.isFailure)

        assertTrue(runCatching { sender.releaseSendHold(review, hold, source.records(), wallet) }.isFailure)
        if (devices.size > 2) {
            eventually { approver.items(cosigner.records(), wallet).singleOrNull()?.canApprove == true }
            approver.approve(review, cosigner.records(), wallet)
            eventually("both approvals arrive") {
                approver.advance(cosigner.records(), wallet)
                source.records().read("$path/commits/${cosigner.index}", cosigner.index) != null
            }
            eventually("only the proposing device shares its signature") {
                sender.advance(source.records(), wallet)
                source.records().read("$path/shares/${source.index}", source.index) != null
            }
        }
        sender.cancel(review, source.records(), wallet)
        eventually("Send remains held after the signed cancellation") {
            sender.items(source.records(), wallet).single().releasableHold == hold
        }
        assertTrue(runCatching { sender.prepare(payees, source.records(), wallet) }.isFailure)
        sender.advance(source.records(), wallet)
        if (devices.size > 2) {
            assertEquals(hold, sender.sendHolds(source.records(), wallet).single())
            assertTrue(runCatching {
                sender.releaseSendHold(review, hold.copy(untilBlock = hold.untilBlock + 1), source.records(), wallet)
            }.isFailure)
            sender.releaseSendHold(review, hold, source.records(), wallet)
        }
        val saved = source.local.getJSONObject("approvals").getJSONObject(id)
        assertTrue(saved.optBoolean("holdReleased"))
        assertFalse(saved.has("nonces") || saved.has("share"))
        assertTrue(sender.sendHolds(source.records(), wallet).isEmpty())
        assertTrue(runCatching {
            sender.approve(review, WalletRecords(source.group, open, source.pins, source.rules.seats), wallet)
        }.isFailure)
        val next = sender.prepare(otherPayees, source.records(), wallet)
        assertTrue(next.review.id != id)

        if (devices.size > 2) {
            assertEquals(hold, approver.sendHolds(cosigner.records(), wallet).single())
            if (verifyRecovery) {
                verifySpentZecRecovery(source, cosigner, sender, approver, scanner, wallet, draft, next) {
                    request(fixture, client, "confirm-zec-spend", "")
                }
            } else {
                request(fixture, client, "expire-zec-payment",
                    doc("height" to hold.untilBlock, "fvk" to wallet.getString("orchard_fvk")).toString())
                scanner.sync(wallet, batches = 64)
            }
            assertTrue(approver.sendHolds(cosigner.records(), wallet).isEmpty())
        }
        assertEquals(verifyRecovery, JSONObject(request(fixture, client, "status")).getBoolean("submission"))
    }

    private fun verifyChangedZecProposal(source: SharedWallet, sender: WalletPayments, wallet: JSONObject,
        snapshot: Map<String, JSONObject>, original: PaymentDraft, changed: PaymentDraft,
    ) {
        val path = "sessions/${original.review.id}"
        val fields = PaymentPart.Proposal.fieldsOf(JSONObject(changed.proposal))
        val rewritten = fields.copyDoc().put("by", source.index)
            .put("sig", SeatSigner.sign(source.group, path, source.index, source.local.getString("signSk"), fields))
        val records = WalletRecords(source.group, snapshot + (path to rewritten), source.pins, source.rules.seats)
        val item = sender.items(records, wallet).single()
        assertEquals(zecApprovalChanged, item.status)
        assertTrue(item.pending)
        assertFalse(item.canApprove || item.canProposeAgain || item.canResend)
        assertTrue(item.canCancel)
        assertNull(item.finishStep)
        assertTrue(sender.sendHolds(records, wallet).any { it.id == original.review.id })
    }

    private suspend fun verifySpentZecRecovery(source: SharedWallet, cosigner: SharedWallet, sender: WalletPayments,
        approver: WalletPayments, scanner: ChainScan, wallet: JSONObject, original: PaymentDraft, next: PaymentDraft,
        confirmSpend: () -> Unit,
    ) {
        val originalId = original.review.id
        val replacement = next.review
        assertTrue(scanner.retainsSpendInputs(JSONObject(original.proposal).getString("pczt"),
            JSONObject(next.proposal).getString("pczt")))
        sender.request(next, source.records(), wallet)
        eventually { approver.items(cosigner.records(), wallet).any { it.review == replacement && it.canApprove } }
        sender.approve(replacement, source.records(), wallet)
        approver.approve(replacement, cosigner.records(), wallet)
        eventually("the new payment reaches its signature threshold") {
            sender.advance(source.records(), wallet)
            approver.advance(cosigner.records(), wallet)
            sender.items(source.records(), wallet).any { it.review == replacement && it.canBuildProof }
        }
        sender.proveAndSubmitForFixture(source, replacement, wallet)
        scanner.sync(wallet)
        assertTrue(scanner.confirmed(replacement.txid))
        fun earlier() = approver.items(cosigner.records(), wallet).single { it.review.id == originalId }
        assertEquals("Cancelled", earlier().status)
        assertTrue(approver.sendHolds(cosigner.records(), wallet).any { it.id == originalId })
        confirmSpend()
        scanner.sync(wallet)
        assertFalse(scanner.confirmed(original.review.txid))
        val stopped = earlier()
        assertEquals(zecFundsSpent, stopped.status)
        assertFalse(stopped.pending || stopped.canApprove || stopped.canCancel || stopped.canProposeAgain ||
            stopped.canResend || stopped.canCheckSubmission || stopped.canReadRawReceipt)
        assertNull(stopped.finishStep)
        assertNull(stopped.releasableHold)
        val evidence = checkNotNull(stopped.recoveryEvidence)
        assertEquals(1, evidence.count)
        assertEquals(replacement.txid, evidence.transactions.single().txid)
        assertEquals(ActivityOutcome.Failed, activityOutcome(stopped.status))
    }

    private suspend fun verifyZecDeadline(devices: List<SharedWallet>, wallet: JSONObject,
        scanner: ChainScan, light: LightWallet, fixture: HttpUrl, client: OkHttpClient,
    ) {
        val source = devices.first()
        val cosigner = devices.last()
        val observer = devices[1]
        val sender = WalletPayments(source, scanner, light)
        val approver = WalletPayments(cosigner, scanner, light)
        val reader = WalletPayments(observer, scanner, light)
        val recipient = RustEngine.document("accountNew", "mainnet").getString("address")
        val draft = sender.prepare(listOf(PaymentRecipient(recipient, 250_000)), source.records(), wallet)
        val review = draft.review
        val id = review.id
        val deadline = review.expiry
        fun attempts() = request(fixture, client, "payment-attempts").toInt()
        fun setTip(height: Long) { request(fixture, client, "advance-zec-deadline", height.toString()) }
        fun state(controller: WalletPayments, device: SharedWallet) = controller.items(device.records(), wallet).single()
        sender.request(draft, source.records(), wallet)
        val beforeSign = source.records()
        assertTrue(reader.items(beforeSign, wallet).single().canApprove)
        sender.approve(review, source.records(), wallet)
        eventually { state(approver, cosigner).canApprove }
        approver.approve(review, cosigner.records(), wallet)
        eventually("the exact payment has both signatures") {
            sender.advance(source.records(), wallet)
            approver.advance(cosigner.records(), wallet)
            state(sender, source).canBuildProof
        }
        sender.buildProof(review, wallet)
        val proof = sender.awaitZecProof(source, review, wallet)
        assertEquals(proof, approver.awaitZecProof(cosigner, review, wallet))

        setTip(deadline - 4L)
        scanner.sync(wallet, batches = 64)
        assertEquals(deadline - 4L, scanner.tip)
        assertEquals(ZecPaymentWindow(false, 100), state(sender, source).deadline?.window)
        assertTrue(state(sender, source).canSubmit)
        assertTrue(runCatching { sender.submit(review, proof, wallet) }.exceptionOrNull() is WalletFlowError)
        assertEquals(1, attempts())
        assertTrue(state(sender, source).canResend)

        setTip(deadline - 3L)
        assertTrue(state(approver, cosigner).canSubmit)
        assertTrue(runCatching { approver.submit(review, proof, wallet) }.isFailure)
        assertFalse(cosigner.local.optJSONObject("submissions")?.has(id) == true)
        assertTrue(runCatching { reader.approve(review, beforeSign, wallet) }.isFailure)
        assertFalse(observer.local.optJSONObject("approvals")?.has(id) == true)
        assertEquals(1, attempts())
        scanner.sync(wallet)
        val closed = state(approver, cosigner)
        assertEquals(zecWindowClosed, closed.status)
        assertEquals(ZecPaymentWindow(true, 75), closed.deadline?.window)
        assertNull(closed.finishStep)
        assertFalse(closed.canApprove || closed.canResend || closed.canProposeAgain)
        assertTrue(closed.canCheckSubmission && closed.pending)
        assertFalse(state(sender, source).canResend)
        assertTrue(runCatching { sender.resend(review, wallet) }.isFailure)
        assertEquals(1, attempts())

        setTip(deadline + 2L)
        scanner.sync(wallet)
        assertTrue(state(reader, observer).pending)
        assertTrue(state(reader, observer).canCheckSubmission)
        assertFalse(state(sender, source).canProposeAgain)
        setTip(deadline + 3L)
        scanner.sync(wallet)
        val expired = state(sender, source)
        assertEquals("Expired", expired.status)
        assertTrue(expired.canProposeAgain)
        assertFalse(expired.pending || state(reader, observer).pending)
        assertEquals(1, attempts())
    }

    private suspend fun verifyUnsignedZecReproposal(devices: List<SharedWallet>, wallet: JSONObject,
        scanner: ChainScan, light: LightWallet, fixture: HttpUrl, client: OkHttpClient,
    ) {
        val source = devices.first()
        val peer = devices.last()
        val observer = devices[1]
        val sender = WalletPayments(source, scanner, light)
        val reviewer = WalletPayments(peer, scanner, light)
        val reader = WalletPayments(observer, scanner, light)
        val recipient = RustEngine.document("accountNew", "mainnet").getString("address")
        val note = "Synthetic unsent payment"
        val payees = listOf(PaymentRecipient(recipient, 400_000, "Synthetic memo"))
        val original = sender.prepare(payees, source.records(), wallet, note, priority = true)
        val review = original.review
        val path = "sessions/${review.id}"
        fun setTipWithFunds(height: Long) {
            request(fixture, client, "expire-zec-payment",
                doc("height" to height - 3L, "fvk" to wallet.getString("orchard_fvk")).toString())
            scanner.sync(wallet, batches = 64)
            assertEquals(height, scanner.tip)
        }
        fun originalIn(controller: WalletPayments, device: SharedWallet) =
            controller.items(device.records(), wallet).single { it.review == review }
        sender.request(original, source.records(), wallet)
        eventually { reviewer.items(peer.records(), wallet).any { it.review == review && it.canApprove } }
        eventually { reader.items(observer.records(), wallet).any { it.review == review } }
        assertNull(originalIn(reviewer, peer).renewalMode)
        setTipWithFunds(review.expiry - 3L)
        val expired = originalIn(reviewer, peer)
        assertEquals("Expired", expired.status)
        assertEquals(ZecRenewalMode.Fresh, expired.renewalMode)
        assertFalse(expired.pending || expired.canApprove)
        val renewal = ZecRenewal(review, ZecRenewalMode.Fresh)
        val fresh = reviewer.prepare(payees, peer.records(), wallet, note, priority = true, renewal = renewal)
        assertEquals(payees, fresh.review.recipients)
        assertEquals(note, fresh.walletNote)
        assertEquals(review.fee, fresh.review.fee)
        assertTrue(review.txid != fresh.review.txid)
        assertFalse(scanner.retainsSpendInputs(JSONObject(original.proposal).getString("pczt"),
            JSONObject(fresh.proposal).getString("pczt")))
        val stale = reader.prepare(payees, observer.records(), wallet, note, priority = true, renewal = renewal)
        val snapshot = observer.relay.snapshot()
        val signing = snapshot.getValue(path).copyDoc().put("package", "Synthetic signing history")
        reader.rememberSigning(WalletRecords(observer.group, snapshot + (path to signing), observer.pins, observer.rules.seats))
        val reopened = WalletPayments(observer, scanner, light)
        assertNull(originalIn(reopened, observer).renewalMode)
        setTipWithFunds(review.expiry + 3L)
        assertFalse(originalIn(reopened, observer).pending)
        val refused = runCatching { reopened.request(stale, observer.records(), wallet) }.exceptionOrNull()
        assertTrue(refused?.message?.contains("status changed") == true)
        assertFalse(observer.records().hasSignedPaymentProposal(stale.review.id))

        assertTrue(reviewer.items(peer.records(), wallet).none { it.review.id == fresh.review.id })
        reviewer.request(fresh, peer.records(), wallet)
        eventually { sender.items(source.records(), wallet).any { it.review == fresh.review && it.canApprove } }
        reviewer.approve(fresh.review, peer.records(), wallet)
        sender.approve(fresh.review, source.records(), wallet)
        eventually("the fresh proposal has its own new signatures") {
            reviewer.advance(peer.records(), wallet)
            sender.advance(source.records(), wallet)
            reviewer.items(peer.records(), wallet).any { it.review == fresh.review && it.canBuildProof }
        }
        reviewer.proveAndSubmitForFixture(peer, fresh.review, wallet)
        scanner.sync(wallet)
        assertTrue(scanner.confirmed(fresh.review.txid))
        assertFalse(scanner.confirmed(review.txid))
        if (scanner.tip < review.expiry + 3L) {
            request(fixture, client, "advance-zec-deadline", (review.expiry + 3L).toString())
            scanner.sync(wallet)
        }
        assertFalse(originalIn(reopened, observer).pending)
        val blocked = runCatching { reopened.request(stale, observer.records(), wallet) }.exceptionOrNull()
        assertTrue(blocked?.message?.contains("original payment’s status changed") == true)
        assertFalse(observer.records().hasSignedPaymentProposal(stale.review.id))
    }

    private suspend fun verifyPublicZecMaximum(devices: List<SharedWallet>, wallet: JSONObject,
        scanner: ChainScan, light: LightWallet, count: (() -> Int)? = null, receiptMode: ((String) -> Unit)? = null,
    ) {
        val source = devices.first()
        val cosigner = devices.last()
        val sender = WalletPayments(source, scanner, light)
        val approver = WalletPayments(cosigner, scanner, light)
        val public = "t3Vz22vK5z2LcKEdg16Yv4FFneEL1zg9ojd"
        val balance = scanner.sync(wallet)
        val max = checkNotNull(maximumZecPayment(balance, WalletNetwork.Mainnet, public))
        assertEquals(985_000L, max.amount)
        assertEquals(15_000L, max.fee)
        assertEquals(null, maximumZecPayment(balance, WalletNetwork.Testnet, public))
        assertEquals(0L, maximumZecPayment(doc("max_send" to 4_000L), WalletNetwork.Mainnet, public)?.amount)
        val draft = sender.prepare(listOf(PaymentRecipient(public, max.amount)), source.records(), wallet)
        val review = draft.review
        assertEquals(max.fee, review.fee)
        assertEquals(review.fee, review.standardFee)
        assertEquals(1_000_000L, review.fee + review.amount)
        assertEquals(listOf(PaymentRecipient(public, max.amount)), review.recipients)
        sender.request(draft, source.records(), wallet)
        eventually { approver.items(cosigner.records(), wallet).singleOrNull()?.canApprove == true }
        assertEquals(review, approver.items(cosigner.records(), wallet).single().review)
        sender.approve(review, source.records(), wallet)
        approver.approve(review, cosigner.records(), wallet)
        eventually("the public ZEC maximum signatures") {
            sender.advance(source.records(), wallet)
            approver.advance(cosigner.records(), wallet)
            sender.items(source.records(), wallet).single().canBuildProof
        }
        val raw = if (count != null) verifyInterruptedZecSubmission(source, sender, wallet, review, count)
            else { sender.proveAndSubmitForFixture(source, review, wallet); null }
        assertEquals(0L, scanner.sync(wallet).getLong("spendable"))
        assertTrue(scanner.confirmed(review.txid))
        if (raw != null && receiptMode != null) {
            verifyRawZecReceipt(approver, cosigner, wallet, review, raw, receiptMode)
        }
        if (count != null) {
            sender.resend(review, wallet)
            assertEquals(2, count())
        }
    }

    private suspend fun verifyInterruptedZecSubmission(source: SharedWallet, sender: WalletPayments,
        wallet: JSONObject, review: PaymentReview, count: () -> Int,
    ): RawZecReceipt {
        val error = runCatching { sender.proveAndSubmitForFixture(source, review, wallet) }.exceptionOrNull()
        assertTrue(error is WalletFlowError)
        assertEquals(1, count())
        fun state() = sender.items(source.records(), wallet).single()
        eventually("the interrupted ZEC payment can be checked and retried") { state().canResend }
        assertTrue(state().canCheckSubmission)
        assertEquals("Submission unverified · checking the chain", state().status)
        assertFalse(state().canBuildProof)
        assertFalse(state().canReadRawReceipt)
        assertTrue(runCatching { sender.rawReceiptReader(review, source.records(), wallet) }.isFailure)

        val submissions = source.local.getJSONObject("submissions").copyDoc()
        val older = submissions.copyDoc().apply { getJSONObject(review.id).remove("fingerprint") }
        source.saveLocal("submissions" to older)
        assertTrue(state().canCheckSubmission)
        assertFalse(state().canResend)
        source.saveLocal("submissions" to submissions)

        val original = checkNotNull(source.records().part(review.id, PaymentPart.Final)?.optJSONObject("final"))
        val changed = original.copyDoc().put("tx_hex", "00")
        source.writePart(review.id, PaymentPart.Final, doc("final" to changed), "complete")
        eventually("the changed final bytes") {
            source.records().part(review.id, PaymentPart.Final)?.optJSONObject("final")?.text("tx_hex") == "00"
        }
        val refusal = runCatching { sender.resend(review, wallet) }.exceptionOrNull()
        assertTrue(refusal?.message?.contains("does not match the original submission") == true)
        assertEquals(1, count())
        source.writePart(review.id, PaymentPart.Final, doc("final" to original), "complete")
        eventually("the original final bytes") {
            source.records().part(review.id, PaymentPart.Final)?.optJSONObject("final")?.text("tx_hex") == original.text("tx_hex")
        }
        sender.resend(review, wallet)
        assertEquals(2, count())
        val read = sender.rawReceiptReader(review, source.records(), wallet)()
        assertFalse(read.fromChain)
        assertTrue(read.hex == original.text("tx_hex"))
        return read
    }

    private fun verifyRawZecReceipt(approver: WalletPayments, cosigner: SharedWallet, wallet: JSONObject,
        review: PaymentReview, original: RawZecReceipt, mode: (String) -> Unit,
    ) {
        assertTrue(approver.items(cosigner.records(), wallet).single().canReadRawReceipt)
        val load = approver.rawReceiptReader(review, cosigner.records(), wallet)
        mode("unmined")
        assertTrue(runCatching(load).exceptionOrNull()?.message?.contains("confirmed transaction") == true)
        mode("changed")
        assertTrue(runCatching(load).isFailure)
        mode("confirmed")
        val fromChain = load()
        assertTrue(fromChain.fromChain)
        assertTrue(fromChain.hex == original.hex)
        assertEquals(original.bytes, fromChain.bytes)
    }

    private suspend fun verifyPublicZec(
        devices: List<SharedWallet>, light: LightWallet, fixture: HttpUrl, client: OkHttpClient,
    ): PublicZecIdentity {
        val first = devices.first()
        val controllers = devices.map(::PublicZec)
        assertTrue(controllers.first().advance(first.records()).identity == null)
        val addresses = arrayOfNulls<PublicZecIdentity>(devices.size)
        eventually {
            devices.forEachIndexed { index, device ->
                addresses[index] = controllers[index].advance(device.records()).identity
            }
            addresses.all { it != null }
        }
        val address = checkNotNull(addresses.first())
        val prefix = if (first.rules.network == WalletNetwork.Mainnet) "t3" else "t2"
        assertTrue(address.address.startsWith(prefix))
        assertTrue(addresses.all { it == address })
        val snapshot = first.relay.snapshot()
        val seats = JSONObject()
        val records = JSONObject()
        first.rules.seats.forEach {
            seats.put("$it", snapshot.getValue("seats/$it").getString("signPk"))
            records.put("$it", snapshot.getValue("p2sh/$it"))
        }
        request(fixture, client, "public-zec-wallet", doc("group" to first.group, "address" to address.address,
            "threshold" to first.rules.approvals, "records" to records, "seats" to seats,
            "syntheticKeyPackage" to first.local.get("keyPackage").toString()).toString())
        assertEquals(PublicZecBalance(125_000, 2, false), light.publicZecBalance(address))
        request(fixture, client, "public-zec-mode", "empty")
        assertEquals(PublicZecBalance(0, 0, false), light.publicZecBalance(address))
        request(fixture, client, "public-zec-mode", "capped")
        assertEquals(PublicZecBalance(1_000, 100, true), light.publicZecBalance(address))
        for (invalid in listOf("wrong-address", "wrong-script", "duplicate", "overflow")) {
            request(fixture, client, "public-zec-mode", invalid)
            assertThrows(EngineError::class.java) { light.publicZecBalance(address) }
        }
        request(fixture, client, "public-zec-mode", "funded")
        val second = devices[1]
        second.writeSigned("p2sh/2", doc("v" to 1, "key" to address.keys.first()))
        val reopened = PublicZec(first)
        eventually {
            val blocked = reopened.advance(first.records())
            blocked.identity == null && blocked.status.contains("different public ZEC key")
        }
        second.writeSigned("p2sh/2", doc("v" to 1, "key" to address.keys[1]))
        eventually { reopened.advance(first.records()).identity == address }
        return address
    }

    private suspend fun verifyZecMakePublic(
        devices: List<SharedWallet>, address: PublicZecIdentity, wallet: JSONObject, scanner: ChainScan,
        light: LightWallet, fixture: HttpUrl, client: OkHttpClient,
    ) {
        val device = devices.first()
        val peer = devices.last()
        val sender = WalletPayments(device, scanner, light)
        val checker = WalletPayments(peer, scanner, light)
        val amount = 100_001L
        val starting = scanner.sync(wallet).getLong("spendable")
        request(fixture, client, "public-zec-mode", "private-deposit")
        assertEquals(PublicZecBalance(0, 0, false), light.publicZecBalance(address))
        assertThrows(IllegalArgumentException::class.java) { runBlocking {
            sender.prepareMakePublic(amount, "synthetic-different-address", device.records(), wallet)
        } }
        val draft = sender.prepareMakePublic(amount, address.address, device.records(), wallet)
        val move = checkNotNull(draft.publicMove)
        val checked = draft.review
        assertEquals(listOf(PaymentRecipient(address.address, amount)), checked.recipients)
        val publicKeyConflict = address.keys.first()
        peer.writeSigned("p2sh/2", doc("v" to 1, "key" to publicKeyConflict))
        eventually { device.records().read("p2sh/2", 2)?.text("key") == publicKeyConflict }
        assertThrows(WalletFlowError::class.java) { runBlocking {
            sender.request(draft, device.records(), wallet)
        } }
        val verifiedPeerKey = address.keys.last()
        peer.writeSigned("p2sh/2", doc("v" to 1, "key" to verifiedPeerKey))
        eventually { device.records().read("p2sh/2", 2)?.text("key") == verifiedPeerKey }
        assertThrows(IllegalArgumentException::class.java) { runBlocking {
            sender.request(draft.copy(publicMove = move.copy(recipient = move.recipient.copy(amount = amount + 1))),
                device.records(), wallet)
        } }
        assertTrue(sender.items(device.records(), wallet).isEmpty())
        val proposal = JSONObject(draft.proposal)
        assertEquals("Make public ZEC", proposal.getString("note"))
        request(fixture, client, "public-zec-web-check-deposit", doc("pczt" to proposal.getString("pczt"),
            "fvk" to wallet.getString("orchard_fvk"), "txid" to checked.txid, "sighash" to checked.sighash,
            "amount" to amount, "fee" to checked.fee).toString())

        sender.request(draft, device.records(), wallet)
        sender.approve(checked, device.records(), wallet)
        sender.advance(device.records(), wallet)
        assertFalse(sender.items(device.records(), wallet).single().canBuildProof)
        assertEquals(0L, light.publicZecBalance(address).total)
        eventually { checker.items(peer.records(), wallet).any { it.review == checked && it.canApprove } }
        checker.approve(checked, peer.records(), wallet)
        eventually {
            sender.advance(device.records(), wallet)
            checker.advance(peer.records(), wallet)
            sender.items(device.records(), wallet).any { it.review == checked && it.canBuildProof }
        }
        sender.proveAndSubmitForFixture(device, checked, wallet)
        val after = scanner.sync(wallet).getLong("spendable")
        assertTrue(scanner.confirmed(checked.txid))
        assertEquals(starting - amount - checked.fee, after)
        assertEquals(PublicZecBalance(amount, 1, false), light.publicZecBalance(address))
        eventually { sender.items(device.records(), wallet).single().status == "Confirmed on chain" }
    }

    private suspend fun verifyZecMove(
        devices: List<SharedWallet>, address: PublicZecIdentity, wallet: JSONObject, scanner: ChainScan,
        light: LightWallet, fixture: HttpUrl, client: OkHttpClient,
    ) {
        val first = devices.first()
        val origin = PublicZecPayments(first, PublicZec(first), scanner, light)
        val alternate = devices.last()
        val signer = PublicZecPayments(alternate, PublicZec(alternate), scanner, light)
        val draft = origin.prepare(address, wallet)
        val review = draft.review
        assertEquals(125_000L, review.total)
        assertEquals(2, review.inputs)
        assertTrue(review.fee > 0 && review.value + review.fee == review.total)
        assertEquals(wallet.getString("address"), review.destination)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { origin.request(draft.copy(review = review.copy(value = review.value + 1)), address, wallet) }
        }
        origin.request(draft, address, wallet)
        eventually { signer.state(address, wallet, scanner.received(WalletNetwork.Mainnet))?.review == review }
        val webApproval = JSONObject(request(fixture, client, "public-zec-web-approve", doc("pczt" to draft.pczt,
            "fvk" to wallet.getString("orchard_fvk"), "txid" to review.txId, "digest" to review.digest).toString()))
        assertEquals(review.digest, webApproval.getString("digest"))
        first.writeSigned("sweep/1", webApproval.put("v", 1))
        eventually { signer.state(address, wallet, scanner.received(WalletNetwork.Mainnet))?.approvals == 1 }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { signer.send(review, address, wallet, retry = false) }
        }
        signer.approve(review, address, wallet)
        eventually { signer.state(address, wallet, scanner.received(WalletNetwork.Mainnet))?.canSend == true }
        signer.send(review, address, wallet, retry = false)
        scanner.sync(wallet)
        val receipts = scanner.received(WalletNetwork.Mainnet)
        assertTrue(receipts.any { it.txid == review.txId && it.amount == review.value && it.confirmed })
        assertEquals(PublicZecPaymentStatus.Confirmed, signer.state(address, wallet, receipts)?.status)
        assertEquals(PublicZecBalance(0, 0, false), light.publicZecBalance(address))
    }

    private suspend fun verifyPublicZecSend(
        devices: List<SharedWallet>, address: PublicZecIdentity, wallet: JSONObject, scanner: ChainScan,
        light: LightWallet, fixture: HttpUrl, client: OkHttpClient,
    ) {
        val first = devices.first()
        val last = devices.last()
        val origin = PublicZecPayments(first, PublicZec(first), scanner, light, PublicZecKind.Send)
        val signer = PublicZecPayments(last, PublicZec(last), scanner, light, PublicZecKind.Send)
        request(fixture, client, "public-zec-mode", "payment")
        val public = "t3Vz22vK5z2LcKEdg16Yv4FFneEL1zg9ojd"
        val private = RustEngine.document("accountNew", "mainnet").getString("address")
        assertThrows(IllegalArgumentException::class.java) {
            origin.prepare(address, wallet, PaymentRecipient(public, 35_000, "Memo to a public address"))
        }
        val recipients = listOf(PaymentRecipient(public, 35_000), PaymentRecipient(private, 20_000, "Synthetic memo"))
        for (recipient in recipients) {
            val before = light.publicZecBalance(address).total
            val draft = origin.prepare(address, wallet, recipient)
            val checked = draft.review
            assertEquals(recipient.to, checked.destination)
            assertEquals(recipient.amount, checked.value)
            assertEquals(recipient.memo, checked.memo)
            assertEquals(recipient.to == private, checked.shielded)
            assertTrue(checked.change > 0 && checked.total == checked.value + checked.fee + checked.change)
            origin.request(draft, address, wallet)
            eventually { signer.state(address, wallet, scanner.received(WalletNetwork.Mainnet))?.review == checked }
            val webApproval = JSONObject(request(fixture, client, "public-zec-web-approve", doc("pczt" to draft.pczt,
                "fvk" to wallet.getString("orchard_fvk"), "txid" to checked.txId, "digest" to checked.digest,
                "send" to true).toString()))
            assertEquals(checked.digest, webApproval.getString("digest"))
            first.writeSigned("p2sh_send/1", webApproval.put("v", 1))
            eventually { signer.state(address, wallet, scanner.received(WalletNetwork.Mainnet))?.approvals == 1 }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { signer.send(checked, address, wallet, retry = false) }
            }
            signer.approve(checked, address, wallet)
            eventually { signer.state(address, wallet, scanner.received(WalletNetwork.Mainnet))?.canSend == true }
            signer.send(checked, address, wallet, retry = false)
            scanner.sync(wallet)
            val receipts = scanner.received(WalletNetwork.Mainnet)
            signer.checkChainStatus(address, wallet, receipts)
            assertEquals(PublicZecPaymentStatus.Confirmed, signer.state(address, wallet, receipts)?.status)
            assertEquals(before - checked.value - checked.fee, light.publicZecBalance(address).total)
            eventually { origin.state(address, wallet, receipts)?.status == PublicZecPaymentStatus.Reported }
            origin.checkChainStatus(address, wallet, receipts)
            assertEquals(PublicZecPaymentStatus.Confirmed, origin.state(address, wallet, receipts)?.status)
        }
    }

    private suspend fun verifyReplacementWallet(devices: List<SharedWallet>, wallet: JSONObject,
        scanner: ChainScan, light: LightWallet, client: OkHttpClient, expire: ((Long) -> Unit)? = null,
    ) {
        val source = devices.first()
        val cosigner = devices.last()
        val key = randomBytes(32).base64Url()
        val id = RelayAuth.namespace(RelayAuth.credential(key))
        val alias = "zigs-test-replacement-" + randomBytes(8).hex()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val library = WalletLibrary(WalletVault(context, alias))
        val (publicKey, privateKey) = SeatSigner.generate()
        val box = RustEngine.document("boxKeypair")
        val local = doc("uid" to randomBytes(16).hex(), "signerName" to "Synthetic replacement device",
            "signPk" to publicKey, "signSk" to privateKey, "boxPk" to box.getString("pk"), "boxSk" to box.getString("sk"))
        val rules = WalletRules(1, 1, source.rules.network)
        val record = doc("group" to id, "key" to key, "seat" to 1, "creating" to true, "local" to local,
            "walletName" to "Synthetic replacement wallet", "password" to "", "rules" to rules.writeTo(doc()), "pins" to doc())
            .prepareReplacementLink(source.group)
        library.save(record)
        val reopened = WalletLibrary(WalletVault(context, alias))
        val target = SharedWallet(reopened::save, checkNotNull(reopened.pendingReplacement(source.group)),
            client, source.relayAddress.toHttpUrl())
        try {
            val newWallet = verifyReplacementSetup(source, target, light)
            val saved = checkNotNull(reopened.pendingReplacement(source.group))
            reopened.save(saved.finishReplacementLink())
            assertEquals(null, reopened.pendingReplacement(source.group))
            val destination = reopened.replacement(id, source.rules.network)
            assertEquals(RustEngine.call("payeeAddress", newWallet.getString("address")), destination.checkedAddress)
            val move = verifyReplacementPayment(source, cosigner, wallet, destination, scanner, light, expire)
            val receiving = ChainScan(id, light)
            try {
                assertEquals(move.amount, receiving.sync(newWallet, batches = if (expire == null) 8 else 64).getLong("spendable"))
                assertTrue(receiving.received(source.rules.network).any {
                    it.txid == move.txid && it.amount == move.amount && it.confirmed
                })
            } finally { receiving.close() }
        } finally {
            target.relay.close()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
            context.noBackupFilesDir.resolve("$alias.sealed").delete()
        }
    }

    private suspend fun verifyReplacementSetup(source: SharedWallet, target: SharedWallet, light: LightWallet): JSONObject {
        val previousRevision = source.relay.observeRoot().second
        linkWalletReplacement(source, target)
        eventually { source.records().root?.replacementId() == target.group && target.records().root != null }
        assertEquals(source.group, target.records().root?.replacementPredecessor())
        assertFalse(target.records().root?.has("key") == true || source.records().root?.has("key") == true)
        assertThrows(WalletFlowError::class.java) {
            runBlocking { source.relay.write("", doc("movedTo" to null), merge = true, observedRevision = previousRevision) }
        }
        cancelWalletReplacement(source, target.group) { false }
        eventually { source.records().root?.replacementId() == null }
        assertEquals(source.group, target.records().root?.replacementPredecessor())
        val setup = WalletSetup(target, light::height)
        var verified: JSONObject? = null
        eventually("replacement wallet address verification") {
            val step = setup.advance(target.records())
            if (step.canConfirm) setup.confirm(checkNotNull(step.number), target.records())
            verified = step.wallet
            verified != null
        }
        linkWalletReplacement(source, target)
        linkWalletReplacement(source, target)
        eventually { source.records().root?.replacementId() == target.group }
        return checkNotNull(verified)
    }

    private suspend fun verifyReplacementPayment(source: SharedWallet, cosigner: SharedWallet, wallet: JSONObject,
        destination: WalletReplacement, scanner: ChainScan, light: LightWallet, expire: ((Long) -> Unit)? = null,
    ): PaymentReview {
        val id = destination.id
        val checkedAddress = checkNotNull(destination.checkedAddress)
        var localTarget = destination
        var peerTarget = destination.copy(checkedAddress = null)
        val sender = WalletPayments(source, scanner, light, replacement = { localTarget.takeIf { value -> value.id == it } })
        val signer = WalletPayments(cosigner, scanner, light, replacement = { peerTarget.takeIf { value -> value.id == it } })
        eventually { source.records().root?.replacementId() == id && cosigner.records().root?.replacementId() == id }
        assertThrows(IllegalArgumentException::class.java) {
            sender.prepare(listOf(PaymentRecipient(checkedAddress, 50_000)), source.records(), wallet)
        }
        val draft = sender.prepareReplacement(source.records(), wallet)
        val review = draft.review
        assertEquals(id, review.replacementId)
        assertEquals(scanner.maximumSend(), review.amount)
        sender.request(draft, source.records(), wallet)
        eventually { signer.items(cosigner.records(), wallet).singleOrNull() != null }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { cancelWalletReplacement(source, id) { sender.items(it, wallet).any(PaymentState::pending) } }
        }
        val unchecked = signer.items(cosigner.records(), wallet).single()
        assertFalse(unchecked.canApprove)
        assertTrue(unchecked.canCompareReplacementAddress)
        assertThrows(IllegalArgumentException::class.java) {
            signer.compareReplacementAddress(review, wallet.getString("address"), cosigner.records(), wallet)
        }
        assertThrows(IllegalArgumentException::class.java) {
            signer.compareReplacementAddress(review.copy(sighash = "changed"), checkedAddress, cosigner.records(), wallet)
        }
        signer.compareReplacementAddress(review, checkedAddress, cosigner.records(), wallet)
        assertEquals(ReplacementAddressStatus.Matched, signer.items(cosigner.records(), wallet).single().replacementAddress)
        assertFalse(cosigner.local.optJSONObject("approvals")?.has(review.id) == true)
        assertEquals(null, cosigner.records().read("sessions/${review.id}/commits/${cosigner.index}", cosigner.index))
        peerTarget = destination.copy(checkedAddress = wallet.getString("address"))
        assertEquals("The payment address does not match the replacement wallet.", signer.items(cosigner.records(), wallet).single().status)
        assertFalse(signer.items(cosigner.records(), wallet).single().canApprove)
        peerTarget = destination.copy(checkedAddress = null)
        val reopenedSigner = WalletPayments(cosigner, scanner, light)
        assertTrue(reopenedSigner.items(cosigner.records(), wallet).single().canApprove)
        suspend fun authorizeMove(payment: PaymentReview) {
            sender.approve(payment, source.records(), wallet)
            reopenedSigner.approve(payment, cosigner.records(), wallet)
            eventually("replacement payment signatures") {
                sender.advance(source.records(), wallet)
                reopenedSigner.advance(cosigner.records(), wallet)
                sender.items(source.records(), wallet).single { it.review == payment }.canBuildProof
            }
        }
        authorizeMove(review)
        val reviewed = if (expire == null) review else {
            expire(review.expiry + 3L)
            assertEquals(2_500_000L, scanner.sync(wallet, batches = 64).getLong("spendable"))
            val expired = sender.items(source.records(), wallet).single()
            assertEquals("Expired", expired.status)
            assertTrue(expired.canProposeAgain)
            assertFalse(reopenedSigner.items(cosigner.records(), wallet).single().canProposeAgain)
            val mismatched = destination.copy(checkedAddress = RustEngine.document("accountNew", "mainnet").getString("address"))
            localTarget = mismatched
            assertThrows(IllegalArgumentException::class.java) {
                sender.prepareReplacement(source.records(), wallet, ZecRenewal(review, ZecRenewalMode.SameInputs))
            }
            localTarget = destination
            val renewed = sender.prepareReplacement(source.records(), wallet, ZecRenewal(review, ZecRenewalMode.SameInputs))
            assertEquals(review.replacementId, renewed.review.replacementId)
            assertEquals(checkedAddress, renewed.review.recipients.single().to)
            assertEquals(scanner.maximumSend(), renewed.review.amount)
            assertTrue(renewed.review.txid != review.txid)
            assertTrue(scanner.retainsSpendInputs(JSONObject(draft.proposal).getString("pczt"),
                JSONObject(renewed.proposal).getString("pczt")))
            localTarget = mismatched
            assertTrue(runCatching { sender.request(renewed, source.records(), wallet) }.isFailure)
            assertFalse(source.records().hasSignedPaymentProposal(renewed.review.id))
            localTarget = destination
            sender.request(renewed, source.records(), wallet)
            eventually("the renewed replacement move") {
                reopenedSigner.items(cosigner.records(), wallet).any { it.review == renewed.review && it.canCompareReplacementAddress }
            }
            assertFalse(reopenedSigner.items(cosigner.records(), wallet).single { it.review == renewed.review }.canApprove)
            reopenedSigner.compareReplacementAddress(renewed.review, checkedAddress, cosigner.records(), wallet)
            authorizeMove(renewed.review)
            renewed.review
        }
        sender.proveAndSubmitForFixture(source, reviewed, wallet)
        scanner.sync(wallet)
        assertTrue(scanner.confirmed(reviewed.txid))
        if (expire != null) assertFalse(scanner.confirmed(review.txid))
        assertEquals("Confirmed on chain", sender.items(source.records(), wallet).single { it.review == reviewed }.status)
        assertEquals(0L, scanner.maximumSend())
        return reviewed
    }

    private suspend fun setUpPublicSolana(devices: List<SharedWallet>, fixture: HttpUrl,
        client: OkHttpClient): PublicSolanaIdentity {
        val controllers = devices.map(::SolanaSetup)
        val first = devices.first()
        assertEquals("Add public Solana", controllers[0].advance(first.records()).action)
        if (devices.size > 1) assertTrue(controllers[1].advance(devices[1].records()).action == null)
        if (first.websiteOrigin != null) {
            assertTrue(controllers[0].startWebsiteWallet(first.records()))
        } else {
            assertFalse(controllers[0].startWebsiteWallet(first.records()))
            controllers[0].enable(first.records())
        }
        eventually {
            devices.drop(1).all { it.records().read("solstart/1", 1)?.text("cluster") == "mainnet-plain" }
        }
        assertFalse(controllers[0].startWebsiteWallet(first.records()))
        controllers.drop(1).forEachIndexed { index, controller -> controller.enable(devices[index + 1].records()) }
        val result = arrayOfNulls<PublicSolanaIdentity>(devices.size)
        eventually("the verified public Solana address") {
            controllers.forEachIndexed { index, controller ->
                result[index] = controller.advance(devices[index].records()).identity
            }
            result.all { it != null }
        }
        val public = checkNotNull(result[0])
        assertEquals(1, result.map { it?.address }.toSet().size)
        assertEquals(devices.size, result.map { it?.feeAddress }.toSet().size)
        assertEquals(1, result.map { it?.usdcAddress }.toSet().size)
        val setup = Request.Builder().url(fixture.newBuilder().addPathSegment("solana-owner").build())
            .post(public.groupKey.toRequestBody()).build()
        client.newCall(setup).execute().use { assertTrue(it.isSuccessful) }
        val balance = PublicSolanaRpc(client, fixture.newBuilder().addPathSegment("solana").build()).balances(public)
        assertEquals(PublicSolanaBalance("1.234", "2.5", "1.234"), balance)
        assertThrows(IllegalArgumentException::class.java) {
            PublicSolanaRpc(client, fixture.newBuilder().addPathSegment("solana-wrong-network").build()).balances(public)
        }
        return public
    }

    private suspend fun verifyPublicSolana(devices: List<SharedWallet>, wallet: JSONObject,
        fixture: HttpUrl, client: OkHttpClient) {
        val first = devices.first()
        val public = setUpPublicSolana(devices, fixture, client)
        verifyPublicSolanaPayments(devices, public, fixture, client)
        val passphrase = "Synthetic two-chain recovery"
        val file = RecoveryFile.export(first, wallet, passphrase)
        val decoded = RustEngine.document("backupOpen", passphrase, file.content)
        assertEquals("zigs-device-backup", decoded.getString("kind"))
        val solana = decoded.getJSONObject("solana")
        assertEquals(64, solana.getString("solSeed").length)
        assertTrue(!solana.has("r1secret") && !solana.has("r2secret") && !solana.has("nonces"))
        assertTrue(!solana.has("solanaApprovals") && !solana.has("solanaSubmissions"))
        val restored = RecoveryFile.read(file.content, passphrase).bind(first.records(), first.rules).local
        val restoredKeys = verifiedSolanaKeys(restored.getJSONObject("publicSolana"), 1, first.rules, first.records())
        assertEquals(public, restoredKeys.identity)
        assertTrue(restoredKeys.matchesFee(first.records().read("solfee/1", 1)))
        devices[1].writeSigned("solabort/2", doc("reason" to "Synthetic Solana setup stop", "at" to nowMillis()))
        eventually { SolanaSetup(first).advance(first.records()).status == "Device 2 stopped this Solana wallet." }
        assertThrows(WalletFlowError::class.java) {
            RecoveryFile.read(file.content, passphrase).bind(first.records(), first.rules)
        }
    }

    private suspend fun verifyPublicSolanaPayments(devices: List<SharedWallet>, public: PublicSolanaIdentity,
        fixture: HttpUrl, client: OkHttpClient) {
        val first = devices.first()
        val keys = verifiedSolanaKeys(first.local.getJSONObject("publicSolana"), 1, first.rules, first.records())
        val nonce = SolanaEngine.call("publicNonceAddress", keys.feeKey, 0)
        val rpc = PublicSolanaRpc(client, fixture.newBuilder().addPathSegment("solana").build())
        val sender = PublicSolanaPayments(first, rpc)
        val observer = PublicSolanaPayments(devices[1], rpc)
        var fallbackClock = 0L
        val alternate = PublicSolanaPayments(devices.last(), rpc) { fallbackClock }
        request(fixture, client, "solana-wallet", doc("group" to public.address, "payer" to public.feeAddress,
            "payerKey" to keys.feeKey, "nonce" to nonce, "usdc" to public.usdcAddress).toString())
        val recipient = SolanaEngine.call("addressFromKey", SeatSigner.generate().first)
        assertThrows(WalletFlowError::class.java) {
            sender.prepare(SolanaPaymentInput(SolanaPaymentKind.Sol, recipient, "0.01"))
        }
        for (kind in listOf(SolanaPaymentKind.CreateNonce, SolanaPaymentKind.EnableUsdc)) {
            request(fixture, client, "solana-operation", doc("kind" to kind.wire).toString())
            val draft = sender.prepareAccount(kind)
            assertEquals(kind, draft.review.kind)
            assertEquals("5000", draft.review.value("fee"))
            assertEquals("Confirmed on chain", sender.sendAccount(draft).status)
        }
        val swap = sender.prepare(SolanaPaymentInput(SolanaPaymentKind.Sol, recipient, "0.001"))
        sender.publish(swap)
        eventually { sender.rows().any { it.id == swap.id } }
        val stored = first.records().signedPart("solsessions/${swap.id}", "by", "sig",
            SolanaPart.Proposal.fields.toList()) ?: error("Missing synthetic proposal")
        val deadline = java.time.format.DateTimeFormatterBuilder().appendInstant(3).toFormatter()
            .format(java.time.Instant.ofEpochMilli(nowMillis() + 7_200_000))
        val marked = stored.fields.copyDoc().put("swap", "near-sol-zec $recipient $deadline basic")
        first.writeSolanaPart(swap.id, SolanaPart.Proposal, marked)
        eventually { sender.rows().any { it.id == swap.id && it.swap != null } }
        assertThrows(WalletFlowError::class.java) { runBlocking { sender.review(swap.id) } }
        assertThrows(WalletFlowError::class.java) {
            sender.prepare(SolanaPaymentInput(SolanaPaymentKind.Sol, recipient, "0.01"))
        }
        first.writeSolanaPart(swap.id, SolanaPart.Failure, doc("error" to "Synthetic swap was stopped"))
        eventually { first.records().signedPart("solsessions/${swap.id}", "errorBy", "errorSig",
            SolanaPart.Failure.fields.toList()) != null }
        for ((kind, amount) in listOf(SolanaPaymentKind.Sol to "0.01", SolanaPaymentKind.Usdc to "0.5")) {
            val ambiguous = kind == SolanaPaymentKind.Sol
            request(fixture, client, "solana-operation", doc("kind" to kind.wire, "hide" to ambiguous).toString())
            val draft = sender.prepare(SolanaPaymentInput(kind, recipient, amount))
            assertEquals(recipient, draft.review.value("recipient"))
            assertEquals("10000", draft.review.value("fee"))
            val grant = WebsiteGrant(first.group, "https://merchant.example.invalid", public.address, nowMillis())
            val websiteTransfer = sender.websiteTransfers.prepare(grant, draft)
            assertTrue(sender.rows().none { it.id == draft.id })
            val websiteDraft = sender.websiteTransfers.review(grant, websiteTransfer.transaction)
            sender.checkWebsiteDraft(websiteDraft)
            val claimed = sender.websiteTransfers.claim(grant, websiteTransfer.transaction, websiteDraft)
            sender.publish(claimed) { sender.websiteTransfers.requireLiveClaim(grant, websiteTransfer.transaction, websiteDraft) }
            eventually { sender.rows().any { it.id == draft.id } && alternate.rows().any { it.id == draft.id } }
            val row = sender.rows().single { it.id == draft.id }
            val unit = if (kind == SolanaPaymentKind.Sol) "SOL" else "USDC"
            assertEquals("$amount $unit", row.amount)
            assertEquals(recipient, row.recipient)
            assertTrue(row.txId == null)
            val proposed = first.records().signedPart("solsessions/${draft.id}", "by", "sig",
                SolanaPart.Proposal.fields.toList()) ?: error("Missing signed activity test proposal")
            val changed = draft.intent.dropLast(2) + if (draft.intent.endsWith("01")) "02" else "01"
            assertThrows(EngineError::class.java) {
                SolanaEngine.document("plainActivityTerms", changed, draft.pins, draft.message,
                    proposed.fields.getString("feeSig"), "")
            }
            assertTrue(alternate.rows().any { it.id == draft.id && it.needsApproval && it.approvals == 0 })
            val review = sender.review(draft.id)
            assertEquals(draft.review, review.review)
            sender.approve(review)
            eventually { sender.rows().any { it.id == draft.id && it.approvals == 1 && !it.needsApproval } }
            sender.progressPayments()
            val sendsBefore = if (ambiguous) "2" else "3"
            assertEquals(sendsBefore, request(fixture, client, "solana-count"))
            assertEquals(review.review, alternate.review(draft.id).review)
            alternate.approve(alternate.review(draft.id))
            val packager = if (ambiguous) sender else alternate
            val peer = if (ambiguous) alternate else sender
            eventually { packager.rows().any { it.id == draft.id && it.approvals == 2 } }
            assertTrue(packager.advance(draft.id))
            eventually {
                packager.advance(draft.id)
                peer.advance(draft.id)
                listOf(sender, alternate).all { controller ->
                    controller.rows().any { it.id == draft.id && it.status == "Sending" }
                }
            }
            for (device in listOf(first, devices.last())) {
                val approved = device.local.getJSONObject("solanaApprovals").getJSONObject(draft.id)
                assertTrue(approved.has("share") && !approved.has("nonces"))
            }
            if (ambiguous) {
                sender.progressPayments()
                assertTrue(sender.rows().any { it.id == draft.id && it.canRetry && it.status == "Submission unverified" })
                val reopened = PublicSolanaPayments(first, rpc)
                repeat(2) { reopened.progressPayments() }
                assertEquals("3", request(fixture, client, "solana-count"))
                request(fixture, client, "solana-reveal", "")
                reopened.progressPayments()
            } else {
                alternate.progressPayments()
                fallbackClock += 29_999
                alternate.progressPayments()
                assertEquals("3", request(fixture, client, "solana-count"))
                fallbackClock += 1
                alternate.progressPayments()
                assertTrue(alternate.rows().any { it.id == draft.id && it.status == "Confirmed on chain" })
            }
            verifyWebSession(first, draft.id, fixture, client)
            eventually { observer.rows().any { it.id == draft.id && it.status == "Checking on-chain status" && it.slot == null } }
            val independent = observer.checkStatus(draft.id)
            val checked = observer.rows().single { it.id == draft.id }
            assertEquals("Confirmed on chain", checked.status)
            assertEquals(independent.txId, checked.txId)
            assertEquals("$amount $unit", checked.amount)
            assertEquals(recipient, checked.recipient)
            assertTrue(checkNotNull(checked.slot) > 0)
            sender.progressPayments()
            val receipt = sender.checkStatus(draft.id)
            assertEquals("Confirmed on chain", receipt.status)
            assertEquals(receipt, sender.retrySubmission(draft.id))
        }
        assertEquals("4", request(fixture, client, "solana-count"))
    }

    private suspend fun verifySolSwapFunding(devices: List<SharedWallet>, public: PublicSolanaIdentity,
        wallet: JSONObject, scanner: ChainScan, fixture: HttpUrl, client: OkHttpClient) {
        val (sender, cosigner) = devices
        val payout = wallet.getString("address")
        val info = JSONObject(request(fixture, client, "swap-live-info"))
        val provider = LiveSwapQuotes(sender.relay.swapQuotes(), NearSwapSignature(info.getString("publicKey")))
        val addresses = LiveSwapAddresses(LiveSwapRoute.SolToZec, payout, public.address, "Public Solana refund address")
        val ask = LiveSwapRequest(SwapQuoteInput(SwapAsset.Sol, SwapAsset.Zec, "0.01", 50).validated(), addresses)
        val quote = provider.open(ask)
        val rpc = PublicSolanaRpc(client, checkNotNull(fixture.resolve("/solana")))
        val funding = PublicSolSwapFunding(WalletNetwork.Mainnet, provider, { payout })
        val first = PublicSolanaPayments(sender, rpc, funding)
        val second = PublicSolanaPayments(cosigner, rpc, funding)
        val keys = verifiedSolanaKeys(sender.local.getJSONObject("publicSolana"), 1, sender.rules, sender.records())
        val nonce = SolanaEngine.call("publicNonceAddress", keys.feeKey, 0)
        request(fixture, client, "solana-wallet", doc("group" to public.address, "payer" to public.feeAddress,
            "payerKey" to keys.feeKey, "nonce" to nonce, "usdc" to public.usdcAddress).toString())
        request(fixture, client, "solana-operation", doc("kind" to "create-nonce").toString())
        assertEquals("Confirmed on chain", first.sendAccount(first.prepareAccount(SolanaPaymentKind.CreateNonce)).status)
        request(fixture, client, "solana-operation", doc("kind" to "send-sol").toString())
        fun mode(value: String) { request(fixture, client, "swap-live-mode", value) }
        val draft = first.prepareSwap(quote)
        assertTrue(checkNotNull(draft.swap).matches(quote))
        val tooLate = PublicSolSwapFunding(WalletNetwork.Mainnet, provider, { payout }, { quote.cutoff.minusSeconds(1_799) })
        assertFalse(tooLate.withinWindow(PublicSolSwapMark.from(quote)))
        mode("status-substituted")
        assertThrows(IllegalArgumentException::class.java) { runBlocking { first.publish(draft) } }
        assertTrue(first.rows().isEmpty())
        mode("ready")
        first.publish(draft)
        eventually { second.rows().singleOrNull()?.needsApproval == true }
        val firstReview = first.review(draft.id)
        val secondReview = second.review(draft.id)
        assertEquals(draft.swap, secondReview.swap)
        first.approve(firstReview)
        assertFalse(first.advance(draft.id))
        assertEquals("1", request(fixture, client, "solana-count"))
        mode("status-wrong-payout")
        assertThrows(WalletFlowError::class.java) { runBlocking { second.approve(secondReview) } }
        assertFalse(cosigner.local.optJSONObject("solanaApprovals")?.has(draft.id) == true)
        mode("ready")
        second.approve(secondReview)
        eventually { first.rows().singleOrNull()?.approvals == 2 }
        mode("status-substituted")
        assertThrows(IllegalArgumentException::class.java) { runBlocking { first.advance(draft.id) } }
        mode("ready")
        eventually {
            first.advance(draft.id)
            second.advance(draft.id)
            first.rows().singleOrNull()?.status == "Sending"
        }
        mode("paid")
        assertThrows(WalletFlowError::class.java) { runBlocking { first.progressPayments() } }
        assertEquals("1", request(fixture, client, "solana-count"))
        mode("ready")
        first.progressPayments()
        val paid = first.checkStatus(draft.id)
        assertEquals("Confirmed on chain", paid.status)
        assertEquals("2", request(fixture, client, "solana-count"))
        verifyWebSession(sender, draft.id, fixture, client)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { first.prepareSwap(quote) } }
        verifySolSwapDelivery(first, sender, quote, wallet, scanner, provider, paid.txId, fixture, client)
    }

    private suspend fun verifySolSwapDelivery(first: PublicSolanaPayments, sender: SharedWallet, quote: LiveSwapQuote,
        wallet: JSONObject, scanner: ChainScan, provider: LiveSwapQuotes, paid: String, fixture: HttpUrl,
        client: OkHttpClient) {
        val payout = wallet.getString("address")
        val zecTx = request(fixture, client, "swap-zec-payout", wallet.getString("orchard_fvk"))
        val hashes = org.json.JSONArray(listOf(zecTx, "bc".repeat(32), zecTx))
        request(fixture, client, "swap-live-attach",
            doc("address" to quote.deposit, "txId" to paid, "destinationTxs" to hashes).toString())
        request(fixture, client, "swap-live-mode", "paid")
        val progress = provider.status(quote)
        assertEquals(null, first.confirmedSwapDeposit(quote, listOf("ab".repeat(32))))
        val deposit = checkNotNull(first.confirmedSwapDeposit(quote, progress.originTxs))
        assertEquals(paid, deposit)
        assertEquals(null, verifySolSwapPayout(quote, progress, payout, deposit, scanner.received(WalletNetwork.Mainnet)))
        scanner.sync(wallet)
        val received = scanner.received(WalletNetwork.Mainnet)
        assertEquals(null, verifySolSwapPayout(quote, progress, "other wallet", deposit, received))
        assertEquals(null, verifySolSwapPayout(quote, progress, payout, deposit,
            received.map { it.copy(confirmed = false) }))
        val delivered = checkNotNull(verifySolSwapPayout(quote, progress, payout, deposit, received))
        assertEquals("132000000", delivered.zatoshi.toString())
        assertEquals(zecTx, delivered.credits.single().txId)
        val journal = LiveSwapJournal(sender, provider)
        journal.save(quote)
        journal.update(quote, progress)
        journal.saveSolPayout(quote, delivered)
        assertEquals(delivered, journal.records().single().solPayout)
    }

    private suspend fun verifyWebSession(device: SharedWallet, id: String, fixture: HttpUrl, client: OkHttpClient) {
        val prefix = "solsessions/$id"
        eventually { device.relay.snapshot()[prefix]?.text("outcome") == "confirmed" }
        val records = device.relay.snapshot()
        val seats = JSONObject()
        val commits = JSONObject()
        val shares = JSONObject()
        device.rules.seats.forEach { seat ->
            seats.put("$seat", records.getValue("seats/$seat").getString("signPk"))
            records["$prefix/commits/$seat"]?.let { commits.put("$seat", it) }
            records["$prefix/shares/$seat"]?.let { shares.put("$seat", it) }
        }
        val synthetic = doc("group" to device.group, "id" to id, "seats" to seats,
            "session" to records.getValue(prefix), "commits" to commits, "shares" to shares)
        request(fixture, client, "solana-check-session", synthetic.toString())
    }

    private fun request(url: HttpUrl, client: OkHttpClient, path: String, data: String? = null): String {
        val request = Request.Builder().url(url.newBuilder().addPathSegment(path).build())
        if (data != null) request.post(data.toRequestBody())
        return client.newCall(request.build()).execute().use {
            assertTrue("The synthetic Solana endpoint could not process $path.", it.isSuccessful)
            checkNotNull(it.body).string()
        }
    }

    private suspend fun eventually(stage: String = "the wallet state", condition: suspend () -> Boolean) {
        val observed = withTimeoutOrNull(90_000) {
            while (!condition()) delay(300)
            true
        }
        assertTrue("The fixture timed out checking $stage.", observed == true)
    }
}
