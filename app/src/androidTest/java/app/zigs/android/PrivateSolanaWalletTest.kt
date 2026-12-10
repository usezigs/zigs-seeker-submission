package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.math.BigDecimal
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivateSolanaWalletTest {
    private val fixture = "http://127.0.0.1:18808/".toHttpUrl()
    private val relay = "http://127.0.0.1:18787/".toHttpUrl()
    private val client = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).build()

    @Test
    fun androidAndWebAgreeOnThePrivateWallet() = runBlocking(Dispatchers.IO) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("mixedFixture") == "1")
        val network = WalletNetwork.parse(args.getString("fixtureNetwork", "mainnet"))
        val mode = SolanaSetupMode.privateMode(network)
        val light = LightWallet(client, fixture, network)
        light.verifyNetwork()
        val rules = WalletRules(2, 2, network)
        val secret = randomBytes(32).base64Url()
        val group = RelayAuth.namespace(RelayAuth.credential(secret))
        val first = device(group, secret, rules, true)
        val peer = device(group, secret, rules, false)
        try {
            val wallet = verifyZcashWallet(first, peer, light)
            val controller = SolanaSetup(first, mode)
            assertEquals("Add private Solana", controller.advance(first.records()).action)
            controller.enable(first.records())
            eventually("receive the signed Solana start") { peer.records().read("solstart/1", 1)?.text("cluster") == mode.label }
            if (network == WalletNetwork.Mainnet) {
                assertNull(SolanaSetup(first).advance(first.records()).identity)
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { SolanaSetup(first).enable(first.records()) }
                }
            }
            assertEquals("Join Solana setup", SolanaSetup(peer, mode).advance(peer.records()).action)
            var ready: PrivateSolanaIdentity? = null
            var expected: String? = null
            var status = ""
            var peerPhase = ""
            eventually({ "Could not verify private Solana. Android: $status · web: $peerPhase." }) {
                val next = controller.advance(first.records())
                status = next.status
                ready = next.privateIdentity
                val response = webStep(peer)
                val writes = response.getJSONObject("writes")
                writes.keys().forEach { path ->
                    val signed = writes.getJSONObject(path)
                    assertEquals(2, signed.getInt("by"))
                    peer.relay.write(path, signed)
                }
                expected = response.text("address")
                peerPhase = response.getString("phase")
                check(!first.local.getJSONObject(mode.storage).has("stopped")) { status }
                ready != null && expected != null && first.records().read("solfee/2", 2) != null
            }
            val identity = checkNotNull(ready)
            assertEquals(expected, identity.address)
            val prefix = if (network == WalletNetwork.Mainnet) "solana-mainnet:" else ""
            assertTrue(identity.address.matches(Regex(prefix + "02[a-f0-9]{196}")))
            assertEquals(identity, SolanaSetup(first, mode).advance(first.records()).privateIdentity)
            val swap = args.getString("syntheticPrivateSwap")
            if (swap == "zec" || swap == "usdc") {
                checkBalances(first, mode, identity)
                checkProvingSetting(first, peer, identity)
                checkNativeSwap(first, peer, identity, wallet, light, swap)
                return@runBlocking
            }
            checkNetwork(mode)
            checkBalances(first, mode, identity)
            checkDeposit(first, mode, identity)
            checkProvingSetting(first, peer, identity)
            if (args.getString("syntheticPaymentProof") == "1") {
                checkNativeDraft(first, peer, identity, args.getString("syntheticBusinessSolana") == "1",
                    args.getString("syntheticMakeSolPublic") == "1")
            }
            checkPayment(first, peer, identity)
            checkRecovery(first, wallet, mode, identity)
            val done = checkNotNull(peer.records().read("soldone/2", 2))
            peer.writeSigned("soldone/2", SeatSigner.fields(done).put("pdaAddress", "00".repeat(99)))
            eventually("receive the altered address") { first.records().read("soldone/2", 2)?.text("pdaAddress") == "00".repeat(99) }
            assertNull(controller.advance(first.records()).privateIdentity)
            assertTrue(first.local.getJSONObject(mode.storage).has("stopped"))
        } finally {
            first.relay.close()
            peer.relay.close()
        }
    }

    @Test
    fun oneDevicePaysWithPrivateSolana() = verifyPrivateSingleApproval(1)

    @Test
    fun secondDeviceApprovesAndExecutesPrivateSolana() = verifyPrivateSingleApproval(2)

    private fun verifyPrivateSingleApproval(deviceCount: Int) = runBlocking(Dispatchers.IO) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("mixedFixture") == "1" && args.getString("syntheticSinglePrivateApproval") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val stagedKey = context.cacheDir.resolve("synthetic-proving-key.zopro")
        assertTrue("The isolated proof needs its staged public proving key.", stagedKey.isFile)
        val directory = kotlin.io.path.createTempDirectory(context.cacheDir.toPath(), "synthetic-single-approval-").toFile()
        val network = WalletNetwork.parse(args.getString("fixtureNetwork", "mainnet"))
        val rules = WalletRules(deviceCount, 1, network)
        val secret = randomBytes(32).base64Url()
        val group = RelayAuth.namespace(RelayAuth.credential(secret))
        val devices = List(deviceCount) { device(group, secret, rules, it == 0) }
        try {
            stagedKey.copyTo(directory.resolve("transfer_confidential_1_2.zopro"))
            val light = LightWallet(client, fixture, network)
            light.verifyNetwork()
            verifyZcashWallet(devices, light)
            val identities = setupSingleApprovalSolana(devices, SolanaSetupMode.privateMode(network))
            runSingleApprovalPayment(devices, identities, PrivateSolanaProver(client, directory))
        } finally {
            devices.forEach { it.relay.close() }
            directory.deleteRecursively()
        }
    }

    private suspend fun setupSingleApprovalSolana(
        devices: List<SharedWallet>, mode: SolanaSetupMode,
    ): List<PrivateSolanaIdentity> {
        val setup = devices.map { SolanaSetup(it, mode) }
        setup.first().enable(devices.first().records())
        eventually("receive the private Solana start record") {
            devices.all { it.records().read("solstart/1", 1)?.text("cluster") == mode.label }
        }
        devices.indices.drop(1).forEach { setup[it].enable(devices[it].records()) }
        var addresses = emptyList<PrivateSolanaIdentity>()
        eventually("verify the wallet’s private Solana addresses") {
            addresses = devices.zip(setup).mapNotNull { (device, controller) ->
                val progress = controller.advance(device.records())
                check(device.local.optJSONObject(mode.storage)?.has("stopped") != true) { progress.status }
                progress.privateIdentity
            }
            addresses.size == devices.size
        }
        assertEquals(1, addresses.map { it.address }.distinct().size)
        assertEquals(devices.size, addresses.map { it.feeAddress }.distinct().size)
        return addresses
    }

    private suspend fun runSingleApprovalPayment(
        devices: List<SharedWallet>, identities: List<PrivateSolanaIdentity>, prover: PrivateSolanaProver,
    ) {
        val origin = devices.first()
        val executor = devices.last()
        val originIdentity = identities.first()
        val executorIdentity = identities.last()
        val material = origin.local.getJSONObject(originIdentity.mode.storage)
        val scope = doc("label" to originIdentity.mode.label, "seed" to material.getString("solSeed"),
            "group" to material.getString("groupKey"))
        val originFee = checkNotNull(origin.records().read("solfee/1", 1)).getString("key")
        val executorFee = checkNotNull(executor.records().read("solfee/${executor.index}", executor.index)).getString("key")
        val rpc = PublicSolanaRpc(client, url("solana-payment-rpc"), network = origin.rules.network)
        val history = PrivateSolanaHistory(client, url("solana-payment-rpc"), indexer = url("solana-scan-indexer"))
        val draft = PrivateSolanaDrafts(origin, originIdentity, rpc, history, prover)
        PrivateSolanaProvingSettings(origin, originIdentity).enable(PublicSolanaRpc(client, url("solana-private-programs")))
        eventually("read the shared local-proving setting on the executing device") {
            PrivateSolanaProvingSettings(executor, executorIdentity).enabled(executor.records())
        }
        exchange("solana-scan-wallet", scope.toString())
        fun step(action: String, id: String = "fixture-draft", vararg fields: Pair<String, Any>): JSONObject =
            request("solana-native-approval", doc("group" to origin.group, "scope" to scope, "id" to id,
                "action" to action, *fields))
        val recipient = step("draft-target", "fixture-draft", "payer" to originFee).getString("recipient")
        val prepared = draft.prepare(PrivateSolanaPaymentInput(recipient, "0.2"))
        val creation = draft.sign(prepared)
        val verified = step("check-native-draft", "fixture-draft", "fields" to creation.fields,
            "transaction" to creation.transaction, "payer" to originFee, "accountData" to creation.accountData)
        assertEquals("200000000", verified.getString("amount"))
        assertEquals(PrivateSolanaRequestStatus.Checking, draft.request(prepared))
        val id = checkNotNull(draft.pending()).getString("id")
        val path = "solsessions/$id"
        assertNull(executor.records().solanaPart(path, SolanaPart.Proposal))
        exchange("solana-payment-mode", "creation-ready")
        assertEquals(PrivateSolanaRequestStatus.Ready, draft.checkRequest())
        eventually("read the finalized proposal on the approving device") {
            executor.records().solanaPart(path, SolanaPart.Proposal)?.fields?.text("createTx") == creation.txId
        }

        val originApprovals = PrivateSolanaPayments(origin, originIdentity) { rpc to history }
        val approver = PrivateSolanaPayments(executor, executorIdentity) { rpc to history }
        val review = approver.review(id)
        assertEquals(verified.getString("digest"), review.digest)
        approver.approve(review)
        eventually("combine the selected device’s single approval") {
            originApprovals.coordinate()
            approver.progress()
            executor.records().solanaPart(path, SolanaPart.Signed) != null
        }
        val rows = executor.relay.snapshot()
        val seatKeys = doc(*devices.map { "${it.index}" to it.local.getString("signPk") }.toTypedArray())
        val observed = step("verify-one-approval", id, "seatKeys" to seatKeys, "executor" to executor.index,
            "payer" to executorFee, "publication" to checkNotNull(rows[path]),
            "feeRecord" to checkNotNull(rows["solfee/${executor.index}"]),
            "packageKey" to material.getJSONObject("publicKeyPackage"),
            "commit" to checkNotNull(rows["$path/commits/${executor.index}"]),
            "share" to checkNotNull(rows["$path/shares/${executor.index}"]))
        assertEquals(review.digest, observed.getString("digest"))
        if (executor !== origin) {
            assertNull(rows["$path/commits/1"])
            assertNull(rows["$path/shares/1"])
        }
        val executions = PrivateSolanaExecutions(executor, executorIdentity, rpc, history, prover)
        val approved = approver.approved(id)
        eventually("submit the approved payment directly to Solana") {
            val result = executions.submit(approved) { true }
            check(result == null || result == PrivateSolanaExecutionWait.Coordination) { result?.label.orEmpty() }
            result == null
        }
        val pending = executions.visibleReceipts().single { it.id == id }
        assertEquals(PrivateSolanaSettlement.Unverified, pending.status)
        assertEquals(1, step("execution-status", id).getInt("submissions"))
        assertNull(origin.records().solanaPart(path, SolanaPart.Sent))
        executor.saveLocal("privateSolanaExecutions" to null)
        exchange("solana-payment-mode", "execution-history-creation-only")
        val reopened = PrivateSolanaExecutions(executor, executorIdentity, rpc, history, prover)
        assertEquals(PrivateSolanaExecutionWait.Settlement, reopened.submit(approved) { true })
        exchange("solana-payment-mode", "execution-finalized")
        exchange("solana-scan-mode", "spent-at-execution")
        val recovered = reopened.check(id)
        assertEquals(PrivateSolanaSettlement.Confirmed, recovered.status)
        assertEquals(pending.txId, recovered.txId)
        assertEquals("0.2 SOL", recovered.amount)
        assertEquals(recipient, recovered.recipient)
        assertEquals(1, step("execution-status", id).getInt("submissions"))
        eventually("receive the checked receipt on the proposal device") {
            origin.records().solanaPart(path, SolanaPart.Sent)?.fields?.text("txId") == recovered.txId
        }
    }

    private fun device(group: String, secret: String, rules: WalletRules, first: Boolean): SharedWallet {
        val (publicKey, privateKey) = SeatSigner.generate()
        val box = RustEngine.document("boxKeypair")
        val local = doc("uid" to randomBytes(16).hex(), "signerName" to "Synthetic signer",
            "signPk" to publicKey, "signSk" to privateKey, "boxPk" to box.getString("pk"), "boxSk" to box.getString("sk"))
        return SharedWallet({}, doc("group" to group, "key" to secret, "seat" to if (first) 1 else 0,
            "password" to "", "walletName" to "Synthetic private Solana wallet", "creating" to first,
            "rules" to rules.writeTo(JSONObject()), "pins" to JSONObject(), "local" to local), client, relay)
    }

    @Test
    fun movesPublicSolIntoTheSameWalletWithTwoApprovals() = runBlocking(Dispatchers.IO) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("syntheticSharedSolana") == "1")
        val network = WalletNetwork.parse(args.getString("fixtureNetwork", "mainnet"))
        val mode = SolanaSetupMode.privateMode(network)
        val rules = WalletRules(2, 2, network)
        val secret = randomBytes(32).base64Url()
        val group = RelayAuth.namespace(RelayAuth.credential(secret))
        val first = device(group, secret, rules, true)
        val second = device(group, secret, rules, false)
        val light = LightWallet(client, fixture, network)
        try {
            verifyZcashWallet(first, second, light)
            val controllers = listOf(SolanaSetup(first, mode), SolanaSetup(second, mode))
            controllers[0].enable(first.records())
            eventually("receive the signed private Solana start") { second.records().read("solstart/1", 1)?.text("cluster") == mode.label }
            controllers[1].enable(second.records())
            var identity: PrivateSolanaIdentity? = null
            eventually("verify both sides of the same Solana wallet") {
                identity = controllers[0].advance(first.records()).privateIdentity
                val other = controllers[1].advance(second.records()).privateIdentity
                identity != null && other?.address == identity?.address
            }
            val private = checkNotNull(identity)
            checkSharedSolanaMove(first, second, private)
        } finally {
            first.relay.close()
            second.relay.close()
        }
    }

    private suspend fun checkSharedSolanaMove(first: SharedWallet, second: SharedWallet, private: PrivateSolanaIdentity) {
        val network = first.rules.network
        val material = first.local.getJSONObject(private.mode.storage)
        val public = verifiedSharedSolanaKeys(material, first.index, first.rules, first.records())
        val seed = material.getString("solSeed")
        val group = public.identity.groupKey
        exchange("solana-owner", group)
        exchange("solana-wallet", doc("group" to public.identity.address, "payer" to public.identity.feeAddress,
            "payerKey" to public.feeKey, "nonce" to SolanaEngine.call("publicNonceAddress", public.feeKey, 0),
            "usdc" to public.identity.usdcAddress).toString())
        exchange("solana-shared-bind", doc("cluster" to network.solanaCluster, "group" to group, "seed" to seed,
            "amount" to 250_000_001).toString())
        val rpc = PublicSolanaRpc(client, url("solana"), network = network)
        val reader = PrivateSolanaHistory(client, url("solana-scan-chain"), indexer = url("solana-scan-indexer"))
        val sender = PublicSolanaPayments(first, rpc)
        val signer = PublicSolanaPayments(second, rpc)
        assertEquals("1", rpc.balances(public.identity).sol)
        val before = reader.read(private, seed, group).sol.toBigDecimal()
        val input = SolanaPaymentInput(SolanaPaymentKind.Shield, "", "0.250000001")
        assertThrows(WalletFlowError::class.java) { sender.prepare(input) }
        exchange("solana-operation", doc("kind" to "create-nonce").toString())
        assertEquals("Confirmed on chain", sender.sendAccount(sender.prepareAccount(SolanaPaymentKind.CreateNonce)).status)
        exchange("solana-operation", doc("kind" to "shield-sol").toString())
        assertThrows(IllegalArgumentException::class.java) { sender.prepare(input.copy(recipient = public.identity.address)) }
        val draft = sender.prepare(input)
        val pda = SolanaEngine.call("addressFromKey", privateSolanaFields(material, first.index, first.rules, private.mode).getString("pda"))
        assertEquals(pda, draft.review.value("private-owner"))
        assertEquals("250000001", draft.review.value("units"))
        val different = SolanaEngine.call("publicPins", group, public.feeKey, network.solanaCluster, "11".repeat(32))
        assertTrue(SolanaEngine.call("plain_compile_message", draft.intent, different) != draft.message)
        sender.publish(draft)
        eventually("receive the shared move") { signer.rows().any { it.id == draft.id && it.needsApproval } }
        val otherReview = signer.review(draft.id)
        assertEquals(draft.review, otherReview.review)
        sender.approve(sender.review(draft.id))
        sender.progressPayments()
        assertEquals("1", exchange("solana-count"))
        signer.approve(otherReview)
        eventually("collect both signatures and submit the move") {
            sender.progressPayments()
            signer.progressPayments()
            sender.rows().any { it.id == draft.id && it.status == "Confirmed on chain" }
        }
        val row = sender.rows().single { it.id == draft.id }
        assertEquals("0.250000001 SOL", row.amount)
        assertEquals(pda, row.recipient)
        assertEquals("0.749999999", rpc.balances(public.identity).sol)
        val amount = reader.read(private, seed, group).sol.toBigDecimal() - before
        assertEquals(BigDecimal("0.250000001"), amount)
        eventually("receive the move receipt on the second signer") {
            second.records().solanaPart("solsessions/${draft.id}", SolanaPart.Sent) != null
        }
        val snap = second.relay.snapshot()
        val path = "solsessions/${draft.id}"
        val keys = doc("1" to first.local.getString("signPk"), "2" to second.local.getString("signPk"))
        val commits = doc("1" to snap["$path/commits/1"], "2" to snap["$path/commits/2"])
        val shares = doc("1" to snap["$path/shares/1"], "2" to snap["$path/shares/2"])
        exchange("solana-check-session", doc("group" to first.group, "id" to draft.id, "seats" to keys,
            "session" to checkNotNull(snap[path]), "commits" to commits, "shares" to shares).toString())
    }

    private suspend fun verifyZcashWallet(first: SharedWallet, peer: SharedWallet, light: LightWallet): JSONObject =
        verifyZcashWallet(listOf(first, peer), light)

    private suspend fun verifyZcashWallet(devices: List<SharedWallet>, light: LightWallet): JSONObject {
        val setups = devices.map { WalletSetup(it, light::height) }
        devices.forEach { it.relay.awaitSnapshot() }
        var verified: JSONObject? = null
        eventually("verify the Zcash wallet") {
            val steps = devices.zip(setups).map { (device, setup) -> setup.advance(device.records()) }
            when {
                steps.all { it.canConfirm } -> {
                    assertEquals(1, steps.map { it.number }.distinct().size)
                    devices.zip(setups).forEach { (device, setup) ->
                        if (!device.local.has("confirmed")) setup.confirm(checkNotNull(steps[0].number), device.records())
                    }
                }
                steps.all { it.wallet != null } -> verified = steps[0].wallet
            }
            verified != null
        }
        return checkNotNull(verified)
    }

    private fun webStep(peer: SharedWallet): JSONObject {
        val seats = JSONObject()
        val records = peer.records()
        peer.rules.seats.forEach { n -> seats.put("$n", checkNotNull(records.seat(n))) }
        val request = doc("group" to peer.group, "safety" to peer.local.getString("confirmed"), "seats" to seats,
            "records" to JSONObject(peer.relay.snapshot()), "peer" to doc("boxSk" to peer.local.getString("boxSk"),
                "signSk" to peer.local.getString("signSk")))
        return request("solana-private-step", request)
    }

    private fun checkNetwork(mode: SolanaSetupMode) {
        PublicSolanaRpc(client, url("solana-private-programs")).verifyPrivatePrograms(mode)
        for (path in listOf("solana-private-missing", "solana-private-wrong-network")) {
            assertThrows(IllegalArgumentException::class.java) {
                PublicSolanaRpc(client, url(path)).verifyPrivatePrograms(mode)
            }
        }
    }

    private suspend fun checkProvingSetting(first: SharedWallet, peer: SharedWallet, identity: PrivateSolanaIdentity) {
        val settings = PrivateSolanaProvingSettings(first, identity)
        assertFalse(settings.enabled(first.records()))
        val changed = PublicSolanaRpc(client, url("solana-private-changed-prover"))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { settings.enable(changed) } }
        assertNull(first.records().read("solprove/1", 1))
        val ready = PublicSolanaRpc(client, url("solana-private-programs"))
        settings.enable(ready)
        eventually("read the Android local-proving switch on web") {
            peer.records().read("solprove/1", 1)?.opt("local") == true && webStep(peer).opt("localProving") == true
        }
        assertTrue(settings.enabled(first.records()))
        assertEquals(true, first.local.getJSONObject(identity.mode.storage).opt("proveLocal"))
    }

    private suspend fun checkBalances(device: SharedWallet, mode: SolanaSetupMode, identity: PrivateSolanaIdentity) {
        val material = device.local.getJSONObject(mode.storage)
        val seed = material.getString("solSeed")
        val group = material.getString("groupKey")
        exchange("solana-scan-wallet", doc("seed" to seed, "group" to group, "label" to mode.label).toString())
        val reader = PrivateSolanaHistory(client, url("solana-scan-chain"), indexer = url("solana-scan-indexer"))
        for ((state, expectedSol) in listOf("funded" to "1.5", "change" to "0.65", "spent" to "0.25", "empty" to "0")) {
            exchange("solana-scan-mode", state)
            val before = exchange("solana-scan-spends").toInt()
            val balance = reader.read(identity, seed, group)
            if (state != "empty") assertTrue(exchange("solana-scan-spends").toInt() > before)
            assertEquals(PrivateSolanaBalance(36, expectedSol, if (state == "empty") "0" else "3.75",
                if (state == "empty") "0" else "0.125"), balance)
            val web = JSONObject(exchange("solana-scan-web"))
            assertEquals(balance.sol, web.units("lamports", 9))
            assertEquals(balance.usdc, web.units("usdc", 6))
            assertEquals(balance.legacySol, web.units("legacyLamports", 9))
        }
        for ((state, expected) in listOf("lagged" to "reached", "stuck-cursor" to "unreadable",
            "bad-registry" to "registration")) {
            exchange("solana-scan-mode", state)
            try {
                reader.read(identity, seed, group)
                throw AssertionError("The private scanner accepted $state.")
            } catch (error: EngineError) {
                assertTrue(error.message.orEmpty().contains(expected))
            }
        }
        exchange("solana-scan-mode", "empty")
        assertEquals("0", reader.read(identity, seed, group).sol)
    }

    private fun JSONObject.units(field: String, decimals: Int): String =
        BigDecimal(getString(field)).movePointLeft(decimals).stripTrailingZeros().toPlainString()

    private suspend fun checkDeposit(device: SharedWallet, mode: SolanaSetupMode, identity: PrivateSolanaIdentity) {
        val material = device.local.getJSONObject(mode.storage)
        val seed = material.getString("solSeed")
        val group = material.getString("groupKey")
        val feeKey = device.records().read("solfee/${device.index}", device.index)?.getString("key")
        exchange("solana-scan-mode", "funded")
        val held = if (mode == SolanaSetupMode.PrivateMainnet) 1_625_000_000L else 0L
        exchange("solana-deposit-bind", doc("seed" to seed, "group" to group, "label" to mode.label, "fee" to feeKey,
            "amount" to 500_000_000, "held" to held).toString())
        val history = PrivateSolanaHistory(client, url("solana-scan-chain"), indexer = url("solana-scan-indexer"))
        val rpc = PublicSolanaRpc(client, url("solana-deposit-rpc"))
        val controller = PrivateSolanaDeposits(device, identity, rpc, history)
        val journal = SolanaDepositJournal(device, identity)
        val draft = controller.prepare("0.5")
        assertEquals(500_000_000L, draft.amount)
        assertEquals(5_000L, draft.fee)
        assertEquals(held, draft.held)
        assertEquals("0", exchange("solana-deposit-attempts"))
        assertThrows(EngineError::class.java) {
            runBlocking { controller.send(draft.copy(amount = draft.amount + 1)) }
        }
        exchange("solana-deposit-mode", "changed-fee")
        assertThrows(IllegalArgumentException::class.java) { runBlocking { controller.send(draft) } }
        exchange("solana-deposit-mode", "reject-simulation")
        assertThrows(IllegalArgumentException::class.java) { runBlocking { controller.send(draft) } }
        assertTrue(journal.entries().isEmpty())
        assertEquals("0", exchange("solana-deposit-attempts"))

        exchange("solana-deposit-mode", "lost-response")
        val attempt = controller.send(draft)
        assertEquals(SolanaDepositStatus.Unverified, attempt.status)
        val reopened = PrivateSolanaDeposits(device, identity, rpc, history)
        assertEquals(attempt, journal.entry(attempt.txId).receipt)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { reopened.prepare("0.5") } }
        exchange("solana-deposit-mode", "accepted")
        assertEquals(attempt.txId, reopened.retry(attempt.txId).txId)
        assertEquals(SolanaDepositStatus.Submitted, journal.entry(attempt.txId).receipt.status)
        assertEquals("2", exchange("solana-deposit-attempts"))
        assertEquals(SolanaDepositStatus.Submitted, reopened.retry(attempt.txId).status)
        assertEquals("2", exchange("solana-deposit-attempts"))

        exchange("solana-deposit-mode", "wrong-receipt")
        assertThrows(IllegalArgumentException::class.java) { reopened.check(attempt.txId) }
        assertEquals(SolanaDepositStatus.Submitted, journal.entry(attempt.txId).receipt.status)
        exchange("solana-deposit-mode", "finalized")
        assertEquals(SolanaDepositStatus.Confirmed, reopened.check(attempt.txId).status)
        val duplicate = reopened.prepare("0.5")
        assertThrows(IllegalArgumentException::class.java) { runBlocking { reopened.send(duplicate) } }
        assertEquals("2", exchange("solana-deposit-attempts"))

        exchange("solana-deposit-mode", "wrong-note")
        val other = history.read(identity, seed, group, journal.awaitingIndex())
        assertEquals("2", other.sol)
        journal.recordIndexed(other)
        assertEquals(SolanaDepositStatus.Confirmed, journal.entry(attempt.txId).receipt.status)
        exchange("solana-deposit-mode", "indexed")
        val indexed = history.read(identity, seed, group, journal.awaitingIndex())
        assertEquals("2.5", indexed.sol)
        assertEquals(38L, indexed.indexedDeposits[attempt.txId])
        journal.recordIndexed(indexed)
        assertEquals(SolanaDepositStatus.Indexed, journal.entry(attempt.txId).receipt.status)
        assertTrue(journal.awaitingIndex().isEmpty())
    }

    private fun checkRecovery(device: SharedWallet, wallet: JSONObject, mode: SolanaSetupMode, identity: PrivateSolanaIdentity) {
        val passphrase = "synthetic recovery passphrase"
        val export = RecoveryFile.export(device, wallet, passphrase)
        val web = request("solana-private-backup", doc("content" to export.content, "passphrase" to passphrase))
        assertEquals(mode.label, web.getString("cluster"))
        assertEquals(1, web.getInt("seat"))
        assertTrue(web.getBoolean("proveLocal"))
        val restored = RecoveryFile.read(export.content, passphrase).bind(device.records(), device.rules).local
        assertFalse(restored.has("publicSolana"))
        val material = restored.getJSONObject(mode.storage)
        assertEquals(true, material.opt("proveLocal"))
        assertFalse(material.has("r2secret"))
        assertEquals(identity, verifiedPrivateSolanaKeys(material, device.index, device.rules, device.records(), mode).identity)
    }

    private suspend fun checkPayment(first: SharedWallet, peer: SharedWallet, identity: PrivateSolanaIdentity) {
        val id = "mixed-private-payment"
        val path = "solsessions/$id"
        val services = {
            val provider = url("solana-payment-rpc")
            PublicSolanaRpc(client, provider) to PrivateSolanaHistory(client, provider, indexer = url("solana-scan-indexer"))
        }
        fun controller() = PrivateSolanaPayments(first, identity, services = services)
        fun step(action: String, vararg fields: Pair<String, Any>): JSONObject = request(
            "solana-payment-step", doc("group" to first.group, "id" to id, "action" to action, *fields))

        val draft = step("propose")
        val digest = draft.getString("digest")
        peer.relay.write(path, draft.getJSONObject("withProposal"))
        peer.relay.write("$path/commits/2", draft.getJSONObject("withCommitment"))
        eventually("read the private Solana proposal") { controller().rows().any { it.id == id } }
        val proposal = controller().rows().single { it.id == id }
        assertEquals(2, proposal.proposer)
        assertTrue(checkNotNull(proposal.createdAt) > 0)
        assertEquals(PrivateSolanaApprovalState.Review, proposal.state)
        exchange("solana-payment-mode", "wrong-owner")
        assertThrows(EngineError::class.java) { runBlocking { controller().review(id) } }
        exchange("solana-payment-mode", "ready")
        exchange("solana-scan-mode", "spent")
        assertThrows(EngineError::class.java) { runBlocking { controller().review(id) } }
        exchange("solana-scan-mode", "funded")

        val checked = controller().review(id)
        assertEquals(digest, checked.digest)
        assertEquals("0.2 SOL", checked.amount)
        assertEquals("0.0000012 SOL", checked.treeFee)
        assertTrue(checked.canApprove)
        controller().approve(checked)
        eventually("read Android’s private Solana approval") {
            peer.records().read("$path/commits/1", 1)?.text("digest") == digest
        }
        val commit = checkNotNull(peer.records().read("$path/commits/1", 1))
        val wrong = step("wrong-package").getJSONObject("withPackage")
        peer.relay.write(path, wrong, merge = true)
        eventually("read the mismatched signing package") {
            first.records().solanaPart(path, SolanaPart.Package)?.fields?.text("package") == wrong.text("package")
        }
        controller().progress()
        assertNull(first.records().read("$path/shares/1", 1))
        val packet = step("package", "commitment" to commit.getString("commitments"))
        peer.relay.write(path, packet.getJSONObject("withPackage"), merge = true)
        peer.relay.write("$path/shares/2", packet.getJSONObject("withPeerShare"))
        eventually("publish Android’s private Solana signature share") {
            controller().progress()
            peer.records().read("$path/shares/1", 1)?.text("digest") == digest
        }
        val share = checkNotNull(peer.records().read("$path/shares/1", 1))
        val proof = step("aggregate", "share" to share.getString("share"))
        peer.relay.write(path, proof.getJSONObject("withSignature"), merge = true)
        eventually("verify the mixed Android/web group signature") {
            controller().rows().any { it.id == id && it.state == PrivateSolanaApprovalState.GroupApproved }
        }
        val saved = first.local.getJSONObject("privateSolanaApprovals").getJSONObject(id)
        assertFalse(saved.has("nonces"))
        assertEquals(share.getString("share"), saved.getString("share"))

        val duplicateId = "mixed-duplicate-payment"
        val duplicate = step("duplicate", "duplicateId" to duplicateId)
        peer.relay.write("solsessions/$duplicateId", duplicate.getJSONObject("withProposal"))
        eventually("read the repeated private proposal") { controller().rows().any { it.id == duplicateId } }
        assertThrows(EngineError::class.java) { runBlocking { controller().review(duplicateId) } }
    }

    private suspend fun checkNativeDraft(first: SharedWallet, peer: SharedWallet, identity: PrivateSolanaIdentity,
        business: Boolean, makePublic: Boolean) {
        require(!(business && makePublic))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val publicKey = java.io.File(context.cacheDir, "synthetic-proving-key.zopro")
        val directory = kotlin.io.path.createTempDirectory(context.cacheDir.toPath(), "synthetic-payment-").toFile()
        try {
            publicKey.copyTo(directory.resolve("transfer_confidential_1_2.zopro"))
            val provider = url("solana-payment-rpc")
            val rpc = PublicSolanaRpc(client, provider, network = first.rules.network)
            val history = PrivateSolanaHistory(client, provider, indexer = url("solana-scan-indexer"))
            val prover = PrivateSolanaProver(client, directory)
            val controller = PrivateSolanaDrafts(first, identity, rpc, history, prover)
            val staged = "synthetic-draft-context"
            fun step(action: String, vararg fields: Pair<String, Any>): JSONObject = request(
                "solana-payment-step", doc("group" to first.group, "id" to staged, "action" to action, *fields))
            step("propose")
            exchange("solana-scan-mode", "funded")
            val targets = step("draft-target")
            val recipient = targets.getString(if (makePublic) "publicRecipient" else "recipient")
            val publicBalance = if (makePublic) verifiedSharedSolanaKeys(first.local.getJSONObject(identity.mode.storage),
                first.index, first.rules, first.records()).identity else null
            if (publicBalance != null) {
                assertEquals(publicBalance.address, recipient)
                assertEquals("0", rpc.balances(publicBalance).sol)
            }
            val payer = checkNotNull(first.records().read("solfee/1", 1)).getString("key")
            val withdrawal = controller.prepare(PrivateSolanaPaymentInput(targets.getString("publicRecipient"),
                "0.2", public = true))
            val withdrawalCreation = controller.sign(withdrawal)
            val verifiedWithdrawal = step("check-native-draft", "fields" to withdrawalCreation.fields,
                "transaction" to withdrawalCreation.transaction, "payer" to payer,
                "accountData" to withdrawalCreation.accountData)
            assertEquals("200000000", verifiedWithdrawal.getString("amount"))
            val input = PrivateSolanaPaymentInput(recipient, "0.2", public = makePublic)
            exchange("solana-scan-mode", "wrong-proof")
            assertThrows(EngineError::class.java) { runBlocking { controller.prepare(input) } }
            exchange("solana-scan-mode", "funded")
            val payout = if (business) businessPayout(first, recipient) else null
            val draft = when {
                makePublic -> controller.prepareMakePublic("0.2")
                payout != null -> controller.prepareBusiness(payout.payout)
                else -> controller.prepare(input)
            }
            if (makePublic) {
                val move = checkNotNull(draft.walletMove)
                val otherAddress = SolanaEngine.call("addressFromKey", "14".repeat(32))
                assertThrows(IllegalArgumentException::class.java) { runBlocking {
                    controller.sign(draft.copy(walletMove = move.copy(destination = otherAddress)))
                } }
            }
            val review = JSONObject(draft.review)
            assertEquals(recipient, review.getString("recipient"))
            assertEquals("200000000", review.getString("amount"))
            val signed = controller.sign(draft)
            val verified = step("check-native-draft", "fields" to signed.fields, "transaction" to signed.transaction,
                "payer" to payer, "accountData" to signed.accountData)
            assertEquals(review.getString("digest"), verified.getString("digest"))
            assertEquals("200000000", verified.getString("amount"))
            val request = if (payout == null) controller.request(draft) else {
                assertThrows(IllegalArgumentException::class.java) { runBlocking { controller.request(draft) } }
                assertThrows(IllegalArgumentException::class.java) { runBlocking { controller.requestBusiness(draft) { false } } }
                assertNull(controller.pending())
                controller.requestBusiness(draft) { payout.workspace.claimPrivateBatchItem(payout.page, it) }
            }
            assertEquals(PrivateSolanaRequestStatus.Checking, request)
            val id = checkNotNull(controller.pending()).getString("id")
            assertEquals(makePublic, controller.pending()?.opt("walletMove") == true)
            if (payout != null) {
                assertEquals(payout.payout.proposalId, id)
                assertFalse(payout.workspace.claimPrivateBatchItem(payout.page, payout.payout))
            }
            assertEquals(PrivateSolanaRequestStatus.Checking, controller.checkRequest())
            assertNull(peer.records().solanaPart("solsessions/$id", SolanaPart.Proposal))
            exchange("solana-payment-mode", "creation-substituted")
            assertThrows(IllegalArgumentException::class.java) { runBlocking { controller.checkRequest() } }
            assertNull(peer.records().solanaPart("solsessions/$id", SolanaPart.Proposal))
            exchange("solana-payment-mode", "creation-ready")
            assertEquals(PrivateSolanaRequestStatus.Ready, controller.checkRequest())
            eventually("receive the verified Android proposal") {
                peer.records().solanaPart("solsessions/$id", SolanaPart.Proposal)?.fields?.text("createTx") == signed.txId
            }
            assertNull(controller.pending())
            val path = "solsessions/$id"
            fun approveStep(action: String, vararg fields: Pair<String, Any>): JSONObject = request(
                "solana-payment-step", doc("group" to first.group, "id" to id, "action" to action, *fields))
            val opened = approveStep("accept-native-proposal", "publication" to checkNotNull(peer.relay.snapshot()[path]),
                "signerKey" to first.local.getString("signPk"))
            val digest = opened.getString("digest")
            val executions = PrivateSolanaExecutions(first, identity, rpc, history, prover)
            var elapsed = 0L
            val progress = PrivateSolanaExecutionProgress { elapsed }
            var status = emptyMap<String, PrivateSolanaSendProgress>()
            suspend fun stepExecution(canContinue: Boolean = true) {
                progress.advance(executions, { canContinue }) { status = it }
                elapsed += 15_000
            }
            assertTrue(executions.candidates().isEmpty())
            peer.relay.write("$path/commits/2", opened.getJSONObject("commit"))
            val approvals = PrivateSolanaPayments(first, identity) { rpc to history }
            val checked = approvals.review(id)
            if (payout != null) assertEquals(checked, controller.existingBusiness(payout.payout))
            assertEquals(review.getString("digest"), digest)
            assertEquals(digest, checked.digest)
            approvals.approve(checked)
            eventually("receive Android approval for the new proposal") {
                peer.records().read("$path/commits/1", 1)?.text("digest") == digest
            }
            val ownCommit = checkNotNull(peer.records().read("$path/commits/1", 1))
            val packet = approveStep("package", "commitment" to ownCommit.getString("commitments"))
            eventually("receive the Android signing package") {
                approvals.coordinate()
                peer.records().solanaPart(path, SolanaPart.Package)?.fields?.text("package") ==
                    packet.getJSONObject("withPackage").getString("package")
            }
            peer.relay.write("$path/shares/2", packet.getJSONObject("withPeerShare"))
            eventually("combine mixed shares for the Android proposal") {
                approvals.progress()
                peer.records().read("$path/shares/1", 1)?.text("digest") == digest
            }
            val localShare = checkNotNull(peer.records().read("$path/shares/1", 1)).getString("share")
            val aggregate = approveStep("aggregate", "share" to localShare).getJSONObject("withSignature")
            val signature = aggregate.getString("signature")
            eventually("verify approval of the Android proposal") {
                approvals.coordinate()
                peer.records().solanaPart(path, SolanaPart.Signed)?.fields?.text("signature") == signature
            }
            val approved = approvals.review(id)
            assertTrue(approved.canExecute)
            if (makePublic) assertEquals(BalanceMoveDirection.ToPublic.title("SOL"), approvals.rows().single { it.id == id }.title)
            checkProtectedExecution(first, identity, rpc, history, prover, approvals.approved(id))
            approveStep("enable-execution", "signature" to signature)
            stepExecution(canContinue = false)
            assertNull(status[id])
            exchange("solana-payment-mode", "execution-unfunded")
            repeat(4) { stepExecution() }
            assertEquals(PrivateSolanaExecutionWait.FeeFunds.label, status[id]?.label)
            assertEquals(0, approveStep("execution-status").getInt("simulations"))
            assertEquals(0, approveStep("execution-status").getInt("submissions"))
            val refused = if (identity.mode == SolanaSetupMode.PrivateMainnet) 3 else 0
            if (refused > 0) {
                exchange("solana-payment-mode", "execution-refused")
                repeat(refused + 1) { stepExecution() }
                assertTrue(status[id]?.canRetry == true)
                assertEquals(refused, approveStep("execution-status").getInt("simulations"))
                assertEquals(0, approveStep("execution-status").getInt("submissions"))
                progress.retry(id)
            }
            exchange("solana-payment-mode", "execution-pending")
            stepExecution()
            val pending = PrivateSolanaExecutions.receipts(first, identity.mode).single { it.id == id }
            assertEquals(PrivateSolanaSettlement.Unverified, pending.status)
            val reopened = PrivateSolanaExecutionProgress { elapsed }
            reopened.advance(executions, canContinue = { true })
            assertEquals(1, approveStep("execution-status").getInt("submissions"))
            assertEquals(refused + 1, approveStep("execution-status").getInt("simulations"))
            assertEquals(pending, executions.check(id))
            assertNull(peer.records().solanaPart(path, SolanaPart.Sent))
            exchange("solana-payment-mode", "execution-substituted")
            assertThrows(IllegalArgumentException::class.java) { runBlocking { executions.check(id) } }
            assertNull(peer.records().solanaPart(path, SolanaPart.Sent))
            // Lose the submitting device's journal before it has published a receipt.
            first.saveLocal("privateSolanaExecutions" to null)
            exchange("solana-payment-mode", "execution-history-creation-only")
            assertThrows(WalletFlowError::class.java) { runBlocking { executions.check(id) } }
            assertEquals(PrivateSolanaExecutionWait.Settlement, executions.submit(approvals.approved(id)) { true })
            assertEquals(1, approveStep("execution-status").getInt("submissions"))
            assertTrue(executions.visibleReceipts().none { it.id == id })
            assertNull(peer.records().solanaPart(path, SolanaPart.Sent))
            exchange("solana-payment-mode", "execution-finalized")
            exchange("solana-scan-mode", "spent-at-execution")
            val finalized = executions.check(id)
            assertEquals(PrivateSolanaSettlement.Confirmed, finalized.status)
            assertEquals(44L, finalized.slot)
            assertEquals(pending.txId, finalized.txId)
            assertEquals(1, approveStep("execution-status").getInt("submissions"))
            assertEquals(finalized, executions.visibleReceipts().single { it.id == id })
            eventually("receive verified settlement") {
                peer.records().solanaPart(path, SolanaPart.Sent)?.fields?.text("txId") == finalized.txId
            }
            assertEquals(finalized, executions.check(id))
            if (publicBalance != null) {
                assertEquals(publicBalance.address, finalized.recipient)
                assertEquals("0.2", rpc.balances(publicBalance).sol)
            }
            checkRestoredReceipt(first, identity, rpc, history, prover, finalized)
        } finally {
            directory.deleteRecursively()
        }
    }

    private suspend fun checkRestoredReceipt(first: SharedWallet, identity: PrivateSolanaIdentity, rpc: PublicSolanaRpc,
        history: PrivateSolanaHistory, prover: PrivateSolanaProver, original: PrivateSolanaExecutionReceipt) {
        val wallet = checkNotNull(first.records().read("meta/wallet", 1))
        val passphrase = "synthetic recovery passphrase"
        val export = RecoveryFile.export(first, wallet, passphrase)
        val local = RecoveryFile.read(export.content, passphrase).bind(first.records(), first.rules).local
        assertFalse(local.has("privateSolanaExecutions"))
        assertFalse(local.has("privateSolanaApprovals"))
        val record = doc("group" to first.group, "key" to first.groupSecret, "seat" to first.index,
            "password" to "", "walletName" to "Example restored payment wallet", "creating" to false,
            "rules" to first.rules.writeTo(JSONObject()), "pins" to first.pins, "local" to local)
        val observer = SharedWallet({}, record, client, relay)
        try {
            observer.relay.awaitSnapshot()
            val check = PrivateSolanaExecutions(observer, identity, rpc, history, prover)
            val pending = check.visibleReceipts().single { it.id == original.id }
            val payments = PrivateSolanaPayments(observer, identity) { rpc to history }
            val reopened = WalletPage(rules = first.rules, privateSolanaPayments = payments.rows(),
                privateSolanaReceipts = listOf(pending))
            val historyRow = privateSolanaActivity(reopened).single { it.id == original.id }
            assertEquals("Outcome unverified", historyRow.status)
            assertEquals("", historyRow.amount)
            assertEquals(PrivateSolanaSettlement.Unverified, pending.status)
            assertEquals("", pending.amount)
            exchange("solana-payment-mode", "execution-pending")
            assertEquals(pending, check.check(original.id))
            exchange("solana-payment-mode", "execution-substituted")
            assertThrows(IllegalArgumentException::class.java) { runBlocking { check.check(original.id) } }
            exchange("solana-payment-mode", "execution-wrong-slot")
            assertThrows(IllegalArgumentException::class.java) { runBlocking { check.check(original.id) } }
            assertEquals(pending, check.visibleReceipts().single { it.id == original.id })
            exchange("solana-payment-mode", "execution-finalized")
            exchange("solana-scan-mode", "spent-at-execution")
            val payment = payments.approved(original.id, requireOpen = false)
            val material = local.getJSONObject(identity.mode.storage)
            assertThrows(EngineError::class.java) { runBlocking {
                history.spendInputs(identity, material.getString("solSeed"), material.getString("groupKey"), payment.inputIds)
            } }
            val receipt = check.check(original.id)
            assertEquals(PrivateSolanaSettlement.Confirmed, receipt.status)
            assertEquals(original.txId, receipt.txId)
            assertEquals(original.amount, receipt.amount)
            assertEquals(original.recipient, receipt.recipient)
            assertEquals(original.slot, receipt.slot)
            val finalizedRow = privateSolanaActivity(reopened.copy(privateSolanaReceipts = listOf(receipt)))
                .single { it.id == original.id }
            assertEquals("Finalized on Solana", finalizedRow.status)
            assertEquals(original.amount, finalizedRow.amount)
            assertEquals(receipt, PrivateSolanaExecutions(observer, identity, rpc, history, prover).visibleReceipts().single { it.id == original.id })
            assertFalse(observer.local.has("privateSolanaExecutions"))
        } finally {
            exchange("solana-scan-mode", "funded")
            observer.relay.close()
        }
    }

    private data class QueuedBusinessPayout(val workspace: BusinessWorkspace, val page: BusinessPage, val payout: BusinessSolanaPayout)

    private suspend fun businessPayout(wallet: SharedWallet, recipient: String): QueuedBusinessPayout {
        require(wallet.rules.network == WalletNetwork.Mainnet)
        val service = BusinessClient(client, "http://127.0.0.1:18791/".toHttpUrl())
        var profile: BusinessProfile? = null
        val workspace = BusinessWorkspace(service, { profile }, { profile = it })
        val created = workspace.create(workspace.open(), "Example private payroll")
        val scope = checkNotNull(created.snapshot)
        val seed = Request.Builder().url("http://127.0.0.1:18792/seed-batches")
            .post(doc("scope" to scope.id, "actor" to scope.member.id, "walletId" to wallet.group).toString().toRequestBody()).build()
        client.newCall(seed).execute().use { assertTrue(it.isSuccessful) }
        val payroll = workspace.select(created, scope.id, BusinessSection.Payroll, wallet.group)
        val input = BusinessBatchInput("Example pay run", listOf(BusinessBatchEntry("Example payee",
            BusinessPaymentRoute.SolPrivate, recipient, "0.2")))
        val draft = workspace.saveBatch(payroll, null, BusinessBatchKind.Payroll, input)
        val queued = workspace.queueBatch(workspace.reviewBatch(draft))
        val batch = checkNotNull(queued.batches?.selected)
        val authorized = workspace.authorizeBatchItem(queued, batch, batch.rows.single())
        return QueuedBusinessPayout(workspace, queued, BusinessSolanaPayout(batch, authorized.row, authorized.proposalId))
    }

    private suspend fun checkNativeSwap(first: SharedWallet, peer: SharedWallet, identity: PrivateSolanaIdentity,
        wallet: JSONObject, light: LightWallet, destination: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = kotlin.io.path.createTempDirectory(context.cacheDir.toPath(), "synthetic-swap-").toFile()
        val scanner = ChainScan(first.group, light)
        try {
            java.io.File(context.cacheDir, "synthetic-proving-key.zopro")
                .copyTo(directory.resolve("transfer_confidential_1_2.zopro"))
            val info = JSONObject(exchange("swap-live-info"))
            val provider = LiveSwapQuotes(first.relay.swapQuotes(), NearSwapSignature(info.getString("publicKey")))
            val payout = wallet.getString("address")
            val route = if (destination == "zec") LiveSwapRoute.SolToZec else LiveSwapRoute.PrivateSolToUsdc
            val recipient = if (destination == "zec") payout else info.getJSONObject("recipients").getString("usdc")
            val addresses = LiveSwapAddresses(route, recipient, identity.feeAddress, "Synthetic device refund address")
            val quote = provider.open(LiveSwapRequest(SwapQuoteInput(SwapAsset.Sol, route.to, "0.2", 50).validated(), addresses))
            val funding = PrivateSolSwapFunding(identity.mode, provider, { payout })
            val cutoff = PrivateSolSwapMark.from(quote).approvalCutoff
            assertTrue(PrivateSolSwapFunding(identity.mode, provider, { payout }, { cutoff.minusSeconds(1) })
                .withinWindow(PrivateSolSwapMark.from(quote)))
            assertFalse(PrivateSolSwapFunding(identity.mode, provider, { payout }, { cutoff })
                .withinWindow(PrivateSolSwapMark.from(quote)))
            val rpcUrl = url("solana-payment-rpc")
            val rpc = PublicSolanaRpc(client, rpcUrl)
            val history = PrivateSolanaHistory(client, rpcUrl, indexer = url("solana-scan-indexer"))
            val prover = PrivateSolanaProver(client, directory)
            val controller = PrivateSolanaDrafts(first, identity, rpc, history, prover, funding)
            val approvals = PrivateSolanaPayments(first, identity, funding) { rpc to history }
            val executions = PrivateSolanaExecutions(first, identity, rpc, history, prover, funding)
            fun step(id: String, action: String, vararg fields: Pair<String, Any>): JSONObject = request(
                "solana-payment-step", doc("group" to first.group, "id" to id, "action" to action, *fields))
            step("synthetic-swap-context", "propose")
            step("synthetic-swap-context", "draft-target", "target" to quote.deposit)
            exchange("solana-scan-mode", "funded")
            val draft = controller.prepareSwap(quote)
            assertTrue(checkNotNull(draft.swap).matches(quote))
            assertTrue(JSONObject(draft.review).getLong("expiry") <= cutoff.epochSecond)
            val creation = controller.sign(draft)
            assertEquals(draft.swap.mark.wire, creation.fields.getString("swap"))
            val payer = checkNotNull(first.records().read("solfee/1", 1)).getString("key")
            val verified = step("synthetic-swap-context", "check-native-draft", "fields" to creation.fields,
                "transaction" to creation.transaction, "payer" to payer, "accountData" to creation.accountData)
            assertEquals("200000000", verified.getString("amount"))
            assertEquals(PrivateSolanaRequestStatus.Checking, controller.request(draft))
            val id = checkNotNull(controller.pending()).getString("id")
            exchange("solana-payment-mode", "creation-ready")
            assertEquals(PrivateSolanaRequestStatus.Ready, controller.checkRequest())
            val path = "solsessions/$id"
            eventually("receive the signed Android swap proposal") {
                peer.records().solanaPart(path, SolanaPart.Proposal)?.fields?.text("swap") == draft.swap.mark.wire
            }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { controller.prepareSwap(quote) } }
            val opened = step(id, "accept-native-proposal", "publication" to checkNotNull(peer.relay.snapshot()[path]),
                "signerKey" to first.local.getString("signPk"))
            assertEquals(draft.swap.mark.wire, opened.getString("swap"))
            val review = approvals.review(id)
            assertEquals(draft.swap, review.swap)
            exchange("swap-live-mode", "status-wrong-payout")
            assertThrows(WalletFlowError::class.java) { runBlocking { approvals.approve(review) } }
            assertNull(first.records().read("$path/commits/1", 1))
            exchange("swap-live-mode", "ready")
            approvals.approve(review)
            assertTrue(executions.candidates().isEmpty())
            peer.relay.write("$path/commits/2", opened.getJSONObject("commit"))
            eventually("receive the Android swap commitment") {
                peer.records().read("$path/commits/1", 1)?.text("swap") == draft.swap.mark.wire
            }
            val ownCommit = checkNotNull(peer.records().read("$path/commits/1", 1))
            val packet = step(id, "package", "commitment" to ownCommit.getString("commitments"))
            peer.relay.write("$path/shares/2", packet.getJSONObject("withPeerShare"))
            eventually("collect both private SOL swap shares") {
                approvals.coordinate()
                approvals.progress()
                peer.records().read("$path/shares/1", 1)?.text("digest") == opened.getString("digest")
            }
            val ownShare = checkNotNull(peer.records().read("$path/shares/1", 1)).getString("share")
            val aggregate = step(id, "aggregate", "share" to ownShare).getJSONObject("withSignature").getString("signature")
            eventually("verify the mixed private SOL swap approval") {
                approvals.coordinate()
                peer.records().solanaPart(path, SolanaPart.Signed)?.fields?.text("signature") == aggregate
            }
            step(id, "enable-execution", "signature" to aggregate)
            val approved = approvals.approved(id)
            exchange("swap-live-mode", "paid")
            assertThrows(WalletFlowError::class.java) { runBlocking { executions.submit(approved) { true } } }
            assertEquals(0, step(id, "execution-status").getInt("submissions"))
            exchange("swap-live-mode", "ready")
            eventually("send the reviewed swap deposit directly to Solana") {
                executions.submit(approved) { true } != PrivateSolanaExecutionWait.Coordination
            }
            assertEquals(1, step(id, "execution-status").getInt("submissions"))
            exchange("solana-payment-mode", "execution-finalized")
            val receipt = executions.check(id)
            assertEquals(PrivateSolanaSettlement.Confirmed, receipt.status)
            checkPrivateSwapPayout(first, quote, receipt, provider, executions, wallet, scanner)
            eventually("receive the signed swap execution report") {
                first.records().solanaPart(path, SolanaPart.Sent)?.fields?.text("txId") == receipt.txId
            }
            first.saveLocal("privateSolanaExecutions" to null)
            exchange("solana-payment-mode", "execution-wrong-proposal")
            assertNull(executions.confirmedSwapDeposit(quote, listOf(receipt.txId)))
            exchange("solana-payment-mode", "execution-finalized")
            assertEquals(receipt.txId, executions.confirmedSwapDeposit(quote, listOf(receipt.txId)))
        } finally {
            scanner.close()
            directory.deleteRecursively()
        }
    }

    private suspend fun checkPrivateSwapPayout(device: SharedWallet, quote: LiveSwapQuote, receipt: PrivateSolanaExecutionReceipt,
        provider: LiveSwapQuotes, executions: PrivateSolanaExecutions, wallet: JSONObject, scanner: ChainScan) {
        val terms = doc("address" to quote.deposit, "txId" to receipt.txId)
        val zec = quote.request.route == LiveSwapRoute.SolToZec
        if (zec) {
            scanner.sync(wallet)
            val txId = exchange("swap-zec-payout", wallet.getString("orchard_fvk"))
            terms.put("destinationTxs", JSONArray().put(txId))
        }
        exchange("swap-live-attach", terms.toString())
        exchange("swap-live-mode", "paid")
        val progress = provider.status(quote)
        assertNull(executions.confirmedSwapDeposit(quote, listOf("ab".repeat(32))))
        val deposit = checkNotNull(executions.confirmedSwapDeposit(quote, progress.originTxs))
        assertEquals(receipt.txId, deposit)
        val journal = LiveSwapJournal(device, provider)
        journal.save(quote)
        journal.update(quote, progress)
        if (zec) {
            val payout = wallet.getString("address")
            assertNull(verifySolSwapPayout(quote, progress, payout, deposit, scanner.received(WalletNetwork.Mainnet)))
            scanner.sync(wallet)
            val delivered = checkNotNull(verifySolSwapPayout(quote, progress, payout, deposit,
                scanner.received(WalletNetwork.Mainnet)))
            assertEquals("132000000", delivered.zatoshi.toString())
            journal.saveSolPayout(quote, delivered)
            assertEquals(delivered, journal.records().single().solPayout)
        } else {
            val rpc = PublicSolanaRpc(client, url("swap-payout-rpc"))
            exchange("swap-payout-mode", "wrong-mint")
            assertNull(verifyUsdcSwapPayout(quote, progress, deposit, rpc))
            exchange("swap-payout-mode", "changed-owner")
            assertThrows(IllegalArgumentException::class.java) { verifyUsdcSwapPayout(quote, progress, deposit, rpc) }
            exchange("swap-payout-mode", "wrong-recipient")
            assertNull(verifyUsdcSwapPayout(quote, progress, deposit, rpc))
            exchange("swap-payout-mode", "ready")
            val delivered = checkNotNull(verifyUsdcSwapPayout(quote, progress, deposit, rpc))
            assertEquals("132000000", delivered.units.toString())
            journal.saveUsdcPayout(quote, delivered)
            assertEquals(delivered, journal.records().single().usdcPayout)
        }
    }

    private suspend fun checkProtectedExecution(
        first: SharedWallet, identity: PrivateSolanaIdentity, rpc: PublicSolanaRpc,
        history: PrivateSolanaHistory, prover: PrivateSolanaProver, approved: PrivateSolanaApprovedPayment,
    ) {
        val protected = SharedWallet({}, doc("group" to first.group, "key" to first.groupSecret,
            "seat" to first.index, "password" to "", "walletName" to first.walletName,
            "rules" to first.rules.writeTo(JSONObject()), "pins" to first.pins,
            "local" to first.local.copyDoc().put("protectedSolanaExecution", true)), client, relay)
        try {
            protected.relay.awaitSnapshot()
            val payments = PrivateSolanaPayments(protected, identity) { rpc to history }
            assertFalse(payments.review(approved.id).canExecute)
            val execution = PrivateSolanaExecutions(protected, identity, rpc, history, prover)
            assertTrue(execution.candidates().isEmpty())
            val error = assertThrows(IllegalArgumentException::class.java) {
                runBlocking { execution.submit(approved) { true } }
            }
            assertEquals("This wallet’s historical execution recovery is read-only.", error.message)
        } finally {
            protected.relay.close()
        }
    }

    private fun url(path: String): HttpUrl = fixture.newBuilder().addPathSegment(path).build()

    private fun request(path: String, payload: JSONObject): JSONObject = JSONObject(exchange(path, payload.toString()))

    private fun exchange(path: String, payload: String? = null): String {
        val request = Request.Builder().url(url(path)).apply { payload?.let { post(it.toRequestBody()) } }
        return client.newCall(request.build()).execute().use {
            assertTrue("The synthetic endpoint could not process $path.", it.isSuccessful)
            checkNotNull(it.body).string()
        }
    }

    private suspend fun eventually(phase: String, condition: suspend () -> Boolean) =
        eventually({ "Could not $phase." }, condition)

    private suspend fun eventually(describeFailure: () -> String, condition: suspend () -> Boolean) = try {
        withTimeout(45_000) {
            while (!condition()) delay(250)
        }
    } catch (error: TimeoutCancellationException) {
        throw AssertionError(describeFailure(), error)
    }
}
