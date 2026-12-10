package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FileWalletSetupTest {
    private val calls = AtomicInteger()
    private val client = OkHttpClient.Builder().eventListener(object : EventListener() {
        override fun callStart(call: Call) { calls.incrementAndGet() }
    }).build()
    private val rules = FileWalletSetup.rules
    private val passphrase = "Synthetic two-phone recovery check"

    @Test
    fun twoDevicesFinishBothChainsAndRestoreWithoutNetwork() = runBlocking(Dispatchers.IO) {
        val key = randomBytes(32).base64Url()
        val first = device(key, 1)
        val creator = first.wallet.local.getString("signPk")
        val link = FileWalletSetup.invitation(first.wallet.group, key, creator)
        assertEquals(FileSetupInvite(first.wallet.group, key, creator), FileWalletSetup.parseInvitation(link))
        val second = device(key, 2, creator)
        val rogue = device(key, 1)
        rogue.files.advance()
        assertThrows(IllegalArgumentException::class.java) { second.files.importPacket(rogue.files.exportPacket()) }
        assertThrows(IllegalArgumentException::class.java) { second.files.write("seats/1", doc("wrong" to true)) }
        assertThrows(IllegalArgumentException::class.java) { first.files.write("sessions/synthetic", doc("wrong" to true)) }

        first.files.advance()
        val initial = first.files.exportPacket()
        val checkpoint = first.saved.copyDoc()
        val corrupt = initial.take(20) + (if (initial[20] == 'A') 'B' else 'A') + initial.drop(21)
        assertThrows(WalletFlowError::class.java) { second.files.importPacket(corrupt) }
        assertThrows(WalletFlowError::class.java) { first.files.importPacket(initial) }
        assertEquals(2, second.files.importPacket(initial))
        val (secondStep, _) = second.files.advance()
        assertTrue(secondStep.canConfirm)
        first.files.importPacket(second.files.exportPacket())
        val (firstStep, _) = first.files.advance()
        val shown = checkNotNull(firstStep.number)
        assertEquals(secondStep.number, shown)
        first.files.confirm(shown)
        second.files.confirm(shown)
        first.files.advance()
        second.files.importPacket(first.files.exportPacket())
        val before = second.files.progress()
        assertEquals(0, second.files.importPacket(initial))
        assertEquals(before, second.files.progress())
        val divergent = FileDevice(checkpoint)
        divergent.files.write("confirm/1", doc("number" to "different synthetic history"))
        assertThrows(IllegalArgumentException::class.java) { second.files.importPacket(divergent.files.exportPacket()) }
        assertEquals(before, second.files.progress())

        val reopened = FileDevice(first.saved.copyDoc())
        val (a, b) = finish(reopened, second)
        val verified = checkNotNull(a.first.wallet)
        assertEquals(FileWalletSetup.birthday, verified.getLong("birthday"))
        assertEquals(verified.text("address"), b.first.wallet?.text("address"))
        assertTrue(checkNotNull(a.second.solana?.privateIdentity).address.startsWith("solana-mainnet:"))
        assertEquals(a.second.solana?.privateIdentity?.address, b.second.solana?.privateIdentity?.address)
        assertNull(reopened.wallet.records().root?.text("payment"))
        val recovery = RecoveryFile.export(reopened.wallet, verified, passphrase)
        val decoded = RecoveryFile.read(recovery.content, passphrase)
        assertTrue(decoded.paired)
        val savedBefore = reopened.saved.toString()
        val evidence = checkSavedRecovery(reopened.wallet, verified, RecoveryFile.open(recovery.content, passphrase), client)
        assertEquals(setOf(BackupChain.Zcash, BackupChain.Solana), evidence.fingerprints.keys)
        assertTrue(reopened.saved.toString() == savedBefore)
        val security = WalletSecurity(reopened.wallet, verified)
        security.record(evidence, checked = true)
        assertEquals(BackupProgress.Checked, security.read(reopened.wallet.records()).local[BackupChain.Solana])
        val restored = FileDevice(decoded.restorePaired(client))
        val (restoreStep, restoreInfo) = restored.files.restoredState()
        assertEquals(verified.text("address"), restoreStep.wallet?.text("address"))
        assertEquals(a.second.solana?.privateIdentity, restoreInfo.solana?.privateIdentity)
        assertTrue(restoreInfo.restored)
        assertFalse(restoreInfo.canExport)
        assertThrows(IllegalArgumentException::class.java) { restored.files.importPacket(second.files.exportPacket()) }
        assertThrows(IllegalArgumentException::class.java) { PairedWalletJournal(restored.wallet).exportPacket() }
        checkWalletUpdates(reopened, second)
        assertEquals(0, calls.get())

        if (InstrumentationRegistry.getArguments().getString("webFileFixture") == "1") {
            val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
            cache.resolve("synthetic-native-pairing.json").writeText(doc("archive" to recovery.content, "passphrase" to passphrase).toString())
        }
    }

    @Test
    fun acceptsWebSetupFileAndExportsItsAcknowledgment() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("webFileFixture") == "1")
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val input = JSONObject(cache.resolve("synthetic-web-setup.json").readText())
        val browser = FileWalletSetup.parseInvitation(input.getString("invitation"))
        val receiver = device(browser.secret, 2, browser.creator)
        assertEquals(2, receiver.files.importPacket(input.getString("packet")))
        val (step, progress) = receiver.files.advance()
        assertTrue(step.canConfirm)
        assertEquals(browser.creator, receiver.wallet.records().seat(1)?.text("signPk"))
        assertEquals(2, progress.received)
        val output = doc("packet" to receiver.files.exportPacket(), "androidKey" to receiver.wallet.local.getString("signPk"))
        cache.resolve("synthetic-native-reply.json").writeText(output.toString())
        assertEquals(0, calls.get())
    }

    @Test
    fun nativeJournalReopensAndImportsTheBrowserWalletUpdate() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("webWalletUpdate") == "1")
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val input = JSONObject(cache.resolve("synthetic-browser-wallet-update.json").readText())
        val device = FileDevice(input.getJSONObject("device"))
        val journal = PairedWalletJournal(device.wallet)
        val packet = input.getString("packet")
        val session = "sessions/" + input.getString("id")
        assertEquals(1, journal.importPacket(packet))
        assertEquals(0, journal.importPacket(packet))
        assertEquals("synthetic browser commitment", journal.snapshot()["$session/commits/2"]?.text("commitments"))
        assertEquals(1, device.wallet.local.getJSONObject(PairedWalletJournal.storage).getInt("ack"))
        assertEquals(0, calls.get())
    }

    @Test
    fun pairedDevicesRecoverTheExactMainnetPaymentAfterALostResponse() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("mixedFixture") == "1")
        val (first, second) = enrolledPair()
        val (a, _) = finish(first, second)
        val verified = checkNotNull(a.first.wallet)
        val outbound = first.wallet.openPairedUpdates()
        val inbound = second.wallet.openPairedUpdates()

        val fixture = "http://127.0.0.1:18808/".toHttpUrl()
        val fixtureClient = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
        val light = LightWallet(fixtureClient, fixture, WalletNetwork.Mainnet)
        val birth = light.height()
        // The isolated mainnet chain starts at its own fixture height.
        val wallet = verified.copyDoc().put("birthday", birth)
        val funding = Request.Builder().url(fixture.newBuilder().addPathSegment("fund").build())
            .post(wallet.getString("orchard_fvk").toRequestBody()).build()
        fixtureClient.newCall(funding).execute().use { assertTrue(it.isSuccessful) }

        val recipient = RustEngine.document("accountNew", "mainnet").getString("address")
        val recipients = listOf(PaymentRecipient(recipient, 100_000, "Synthetic paired payment"))
        val note = "Synthetic wallet reconciliation note"
        val id = usingScan(first, light, wallet) { payments, records ->
            assertThrows(IllegalArgumentException::class.java) { payments.prepare(recipients, records, wallet, "x".repeat(81)) }
            assertThrows(IllegalArgumentException::class.java) {
                payments.prepare(recipients, records, wallet, "Zigs swap ZEC-SOL basic until 2030-01-02T03:04:05.000Z.")
            }
            val draft = payments.prepare(recipients, records, wallet, "  $note  ")
            assertEquals(note, draft.walletNote)
            val changed = draft.copy(proposal = JSONObject(draft.proposal).put("note", "Changed note").toString())
            assertThrows(IllegalArgumentException::class.java) { runBlocking { payments.request(changed, records, wallet) } }
            assertTrue(first.wallet.records().paymentIds().isEmpty())
            payments.request(draft, records, wallet)
            val published = first.wallet.records()
            assertEquals(note, published.part(draft.review.id, PaymentPart.Proposal)?.text("note"))
            payments.approve(draft.review, published, wallet)
            payments.advance(published, wallet)
            draft.review.id
        }
        assertTrue(inbound.importPacket(outbound.exportPacket()) > 0)
        usingScan(second, light, wallet) { payments, records ->
            assertThrows(IllegalArgumentException::class.java) { payments.prepare(recipients, records, wallet) }
            val request = payments.items(records, wallet).single()
            assertEquals(100_000L, request.review.amount)
            assertEquals(recipient, request.review.recipients.single().to)
            assertEquals("Synthetic paired payment", request.review.recipients.single().memo)
            assertEquals(note, request.walletNote)
            assertTrue(request.canApprove)
            assertFalse(request.canCancel)
            payments.approve(request.review, records, wallet)
            payments.advance(records, wallet)
        }
        assertTrue(outbound.importPacket(inbound.exportPacket()) > 0)
        usingScan(first, light, wallet) { payments, records ->
            payments.advance(records, wallet)
            payments.advance(first.wallet.records(), wallet)
        }
        assertTrue(inbound.importPacket(outbound.exportPacket()) > 0)
        usingScan(second, light, wallet) { payments, records ->
            payments.advance(records, wallet)
            assertFalse(payments.items(second.wallet.records(), wallet).single().canBuildProof)
        }
        assertTrue(outbound.importPacket(inbound.exportPacket()) > 0)
        val txid = usingScan(first, light, wallet) { payments, records ->
            val ready = payments.items(records, wallet).single()
            assertTrue(ready.canBuildProof)
            assertThrows(WalletFlowError::class.java) { runBlocking { payments.proveAndSubmitForFixture(first.wallet, ready.review, wallet) } }
            val unresolved = payments.items(first.wallet.records(), wallet).single()
            assertEquals("Submission unverified · checking the chain", unresolved.status)
            assertFalse(unresolved.canBuildProof)
            ready.review.txid
        }
        val reopened = FileDevice(first.saved.copyDoc())
        val journal = reopened.wallet.openPairedUpdates()
        assertFalse(journal.claimSubmission(txid))
        usingScan(reopened, light, wallet) { payments, records ->
            val confirmed = payments.items(records, wallet).single()
            assertEquals(id, confirmed.review.id)
            assertEquals(txid, confirmed.review.txid)
            assertEquals(note, confirmed.walletNote)
            assertEquals("Confirmed on chain", confirmed.status)
        }
        assertTrue(inbound.importPacket(journal.exportPacket()) > 0)
        usingScan(second, light, wallet) { payments, records ->
            val confirmed = payments.items(records, wallet).single()
            assertEquals(txid, confirmed.review.txid)
            assertEquals("Confirmed on chain", confirmed.status)
        }
        assertEquals(0, calls.get())
    }

    @Test
    fun pairedSolanaBalancesAndDepositAgreeWithWeb() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("mixedFixture") == "1")
        val (first, second) = enrolledPair()
        val (formed, _) = finish(first, second)
        first.wallet.openPairedUpdates()
        val mode = SolanaSetupMode.PrivateMainnet
        val identity = checkNotNull(formed.second.solana?.privateIdentity)
        val material = first.wallet.local.getJSONObject(mode.storage)
        val seed = material.getString("solSeed")
        val group = material.getString("groupKey")
        val fixture = "http://127.0.0.1:18808/".toHttpUrl()
        val fixtureClient = OkHttpClient()
        fun exchange(path: String, data: String? = null): String {
            val request = Request.Builder().url(fixture.resolve(path)!!).apply {
                if (data != null) post(data.toRequestBody())
            }.build()
            return fixtureClient.newCall(request).execute().use {
                assertTrue("The synthetic Solana fixture did not answer.", it.isSuccessful)
                checkNotNull(it.body).string()
            }
        }
        val scope = doc("seed" to seed, "group" to group, "label" to mode.label)
        exchange("solana-scan-wallet", scope.toString())
        val web = JSONObject(exchange("solana-scan-web"))
        assertEquals("1500000000", web.getString("lamports"))
        assertEquals("3750000", web.getString("usdc"))

        val paths = mutableListOf<String>()
        val providerKey = "synthetic-provider-key"
        var changedDeployment = true
        var reviewingPayment = false
        val gateway = torSocketClient(9050).newBuilder().addInterceptor { exchange ->
            val request = exchange.request()
            val url = request.url
            assertEquals("mainnet.helius-rpc.com", url.host)
            assertEquals(setOf("api-key"), url.queryParameterNames)
            assertEquals(providerKey, url.queryParameter("api-key"))
            paths += url.encodedPath
            val rpc = JSONObject(Buffer().also(checkNotNull(request.body)::writeTo).readUtf8())
            val fixturePath = when {
                url.encodedPath.startsWith("/v1/spr/") -> "solana-scan-indexer"
                rpc.text("method") == "getAccountInfo" &&
                    rpc.getJSONArray("params").optJSONObject(1)?.optJSONObject("dataSlice")?.whole("length") == 8L ->
                    if (changedDeployment) "solana-private-changed-prover" else "solana-private-programs"
                reviewingPayment -> "solana-payment-rpc"
                rpc.text("method") in setOf("getSlot", "getAccountInfo") -> "solana-scan-chain"
                else -> "solana-deposit-rpc"
            }
            val local = request.newBuilder().url(fixture.resolve(fixturePath)!!).build()
            fixtureClient.newCall(local).execute().use {
                it.newBuilder().request(request).body(checkNotNull(it.body).bytes().toResponseBody()).build()
            }
        }.build()
        var online = true
        PairedSolanaRoute(gateway, providerKey) { online }.use { connection ->
            connection.verify()
            assertEquals(PrivateSolanaBalance(36, "1.5", "3.75", "0.125"),
                connection.history.read(identity, seed, group))
            assertTrue("/v1/spr/getEncryptedUtxosByTags" in paths)
            assertTrue("/v1/spr/getShieldedTransactionsByNullifiers" in paths)
            exchange("solana-deposit-bind", scope.put("fee", first.wallet.records().read("solfee/1", 1)!!.getString("key"))
                .put("amount", 500_000_000L).put("held", 1_625_000_000L).toString())
            assertThrows(IllegalArgumentException::class.java) { connection.verifyPrograms() }
            assertFalse(connection.programsVerified)
            changedDeployment = false
            connection.verifyPrograms()
            assertTrue(connection.programsVerified)
            val controller = connection.deposits(first.wallet, identity)
            val draft = controller.prepare("0.5")
            assertEquals(500_000_000L, draft.amount)
            assertEquals(5_000L, draft.fee)
            assertEquals("0", exchange("solana-deposit-attempts"))
            exchange("solana-deposit-mode", "lost-response")
            val attempt = controller.send(draft)
            assertEquals(SolanaDepositStatus.Unverified, attempt.status)
            val restarted = FileDevice(first.saved.copyDoc())
            restarted.wallet.openPairedUpdates()
            val journal = SolanaDepositJournal(restarted.wallet, identity)
            assertEquals(attempt, journal.entry(attempt.txId).receipt)
            val resumed = connection.deposits(restarted.wallet, identity)
            exchange("solana-deposit-mode", "finalized")
            assertEquals(SolanaDepositStatus.Confirmed, resumed.retry(attempt.txId).status)
            assertEquals("1", exchange("solana-deposit-attempts"))
            exchange("solana-deposit-mode", "indexed")
            val balance = connection.history.read(identity, seed, group, journal.awaitingIndex())
            journal.recordIndexed(balance)
            assertEquals("2", balance.sol)
            assertEquals("2000000000", JSONObject(exchange("solana-scan-web")).getString("lamports"))
            assertEquals(SolanaDepositStatus.Indexed, journal.entry(attempt.txId).receipt.status)
            reviewingPayment = true
            exchange("solana-scan-wallet", scope.toString())
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val proofStaged = InstrumentationRegistry.getArguments().getString("syntheticPaymentProof") == "1"
            val cache = instrumentation.targetContext.cacheDir
            val keys = if (proofStaged) kotlin.io.path.createTempDirectory(cache.toPath(), "paired-proof-").toFile() else null
            try {
                val prover = keys?.let {
                    File(cache, "synthetic-proving-key.zopro").copyTo(it.resolve("transfer_confidential_1_2.zopro"))
                    PairedZcashRoute(torSocketClient(9050)) { online }.prover(it)
                }
                checkPairedSolanaApprovals(restarted, second, identity, connection, ::exchange, prover)
            } finally {
                keys?.deleteRecursively()
            }
            val requestCount = paths.size
            online = false
            assertThrows(IOException::class.java) { connection.verify() }
            assertEquals(requestCount, paths.size)
        }
        assertEquals(0, calls.get())
    }

    private suspend fun checkPairedSolanaApprovals(initial: FileDevice, second: FileDevice,
        identity: PrivateSolanaIdentity, connection: PairedSolanaRoute, exchange: (String, String?) -> String,
        prover: PrivateSolanaProver?,
    ) {
        second.files.importPacket(initial.files.exportPacket())
        val mode = identity.mode
        val material = initial.wallet.local.getJSONObject(mode.storage)
        val scope = doc("seed" to material.getString("solSeed"), "group" to material.getString("groupKey"), "label" to mode.label)
        val payer = checkNotNull(initial.wallet.records().read("solfee/1", 1)).getString("key")
        connection.enableProving(initial.wallet, identity)
        val (first, session) = if (prover == null) {
            val id = randomBytes(16).hex()
            val proposal = JSONObject(exchange("solana-paired-approval", doc("action" to "propose",
                "scope" to scope, "payer" to payer).toString()))
            initial.wallet.writeSolanaPart(id, SolanaPart.Proposal, proposal)
            initial to id
        } else {
            createPairedSolanaProposal(initial, identity, connection, prover, scope.put("payer", payer), exchange)
        }
        val path = "solsessions/$session"
        val outbound = first.wallet.openPairedUpdates()
        val inbound = second.wallet.openPairedUpdates()
        val peerMaterial = second.wallet.local.getJSONObject(mode.storage)
        val peerIdentity = verifiedPrivateSolanaKeys(peerMaterial, 2, second.wallet.rules, second.wallet.records(), mode).identity
        val author = connection.approvals(first.wallet, identity)
        val peer = connection.approvals(second.wallet, peerIdentity)
        val reviewed = author.review(session)
        assertEquals("0.2 SOL", reviewed.amount)
        author.approve(reviewed)
        assertTrue(inbound.importPacket(outbound.exportPacket()) > 0)
        assertTrue(PrivateSolanaProvingSettings(second.wallet, peerIdentity).enabled(second.wallet.records()))
        val peerReview = peer.review(session)
        assertEquals(reviewed.digest, peerReview.digest)
        assertEquals(reviewed.recipient, peerReview.recipient)
        peer.approve(peerReview)
        peer.coordinate()
        assertNull(second.wallet.records().solanaPart(path, SolanaPart.Package))
        assertTrue(outbound.importPacket(inbound.exportPacket()) > 0)

        author.coordinate()
        author.progress()
        assertTrue(inbound.importPacket(outbound.exportPacket()) > 0)
        peer.progress()
        assertTrue(outbound.importPacket(inbound.exportPacket()) > 0)
        author.coordinate()
        assertTrue(inbound.importPacket(outbound.exportPacket()) > 0)
        assertEquals(PrivateSolanaApprovalState.GroupApproved, peer.rows().single().state)
        assertEquals(author.approved(session), peer.approved(session))
        assertTrue(author.review(session).canExecute)
        assertFalse(peer.review(session).canExecute)

        val commitments = checkNotNull(first.wallet.records().solanaPart(path, SolanaPart.Package)).fields.getString("package")
        val shares = JSONObject()
        first.wallet.rules.seats.forEach {
            shares.put("$it", checkNotNull(first.wallet.records().read("$path/shares/$it", it)).getString("share"))
        }
        val publication = outbound.snapshot().getValue(path)
        val verified = JSONObject(exchange("solana-paired-approval", doc("action" to "verify",
            "group" to first.wallet.group, "id" to session, "scope" to scope,
            "signerKey" to first.wallet.local.getString("signPk"), "publication" to publication,
            "commitments" to JSONObject(commitments), "shares" to shares,
            "packageKey" to material.getJSONObject("publicKeyPackage")).toString()))
        assertEquals(reviewed.digest, verified.getString("digest"))
        if (prover != null) {
            val executor = connection.executions(first.wallet, identity, prover)
            val observer = connection.executions(second.wallet, peerIdentity, prover)
            assertTrue(observer.candidates().isEmpty())
            assertNull(executor.submit(author.approved(session)) { true })
            val uncertain = executor.visibleReceipts().single()
            assertEquals(PrivateSolanaSettlement.Unverified, uncertain.status)
            assertNull(executor.submit(author.approved(session)) { true })
            exchange("solana-payment-mode", "execution-finalized")
            val receipt = executor.check(session)
            assertEquals(uncertain.txId, receipt.txId)
            assertEquals(PrivateSolanaSettlement.Confirmed, receipt.status)
            assertTrue(inbound.importPacket(outbound.exportPacket()) > 0)
            exchange("solana-scan-mode", "spent-at-execution")
            val peerReceipt = observer.check(session)
            assertEquals(receipt.txId, peerReceipt.txId)
            assertEquals(PrivateSolanaSettlement.Confirmed, peerReceipt.status)
            assertEquals(1, JSONObject(exchange("solana-paired-approval", doc("action" to "execution-status",
                "scope" to scope).toString())).getInt("submissions"))
        }
    }

    private suspend fun createPairedSolanaProposal(first: FileDevice, identity: PrivateSolanaIdentity,
        connection: PairedSolanaRoute, prover: PrivateSolanaProver, scope: JSONObject, exchange: (String, String?) -> String,
    ): Pair<FileDevice, String> {
        val payer = scope.getString("payer")
        val target = JSONObject(exchange("solana-paired-approval", doc("action" to "draft-target",
            "scope" to scope, "payer" to payer).toString())).getString("recipient")
        val controller = connection.drafts(first.wallet, identity, prover)
        val draft = controller.prepare(PrivateSolanaPaymentInput(target, "0.2"))
        val creation = controller.sign(draft)
        val verdict = JSONObject(exchange("solana-paired-approval", doc("action" to "check-native-draft",
            "scope" to scope, "payer" to payer, "fields" to creation.fields, "transaction" to creation.transaction,
            "accountData" to creation.accountData).toString()))
        assertEquals("200000000", verdict.getString("amount"))
        assertEquals(PrivateSolanaRequestStatus.Checking, controller.request(draft))
        val pending = checkNotNull(controller.pending())
        val id = pending.getString("id")
        assertEquals(creation.txId, pending.getJSONObject("fields").getString("createTx"))
        val restarted = FileDevice(first.saved.copyDoc())
        restarted.wallet.openPairedUpdates()
        val resumed = connection.drafts(restarted.wallet, identity, prover)
        assertEquals(PrivateSolanaRequestStatus.Checking, resumed.checkRequest())
        exchange("solana-payment-mode", "creation-substituted")
        assertThrows(IllegalArgumentException::class.java) { runBlocking { resumed.checkRequest() } }
        assertNull(restarted.wallet.records().solanaPart("solsessions/$id", SolanaPart.Proposal))
        exchange("solana-payment-mode", "creation-ready")
        assertEquals(PrivateSolanaRequestStatus.Ready, resumed.checkRequest())
        assertNull(resumed.pending())
        return restarted to id
    }

    private suspend fun enrolledPair(): Pair<FileDevice, FileDevice> {
        val key = randomBytes(32).base64Url()
        val first = device(key, 1)
        val second = device(key, 2, first.wallet.local.getString("signPk"))
        first.files.advance()
        second.files.importPacket(first.files.exportPacket())
        val number = checkNotNull(second.files.advance().first.number)
        first.files.importPacket(second.files.exportPacket())
        assertEquals(number, first.files.advance().first.number)
        first.files.confirm(number)
        second.files.confirm(number)
        return first to second
    }

    private suspend fun <T> usingScan(
        device: FileDevice, light: LightWallet, wallet: JSONObject,
        block: suspend (WalletPayments, WalletRecords) -> T,
    ): T {
        val scanner = ChainScan(device.wallet.group, light,
            { device.wallet.local.text("chainSnapshot") }, { device.wallet.saveLocal("chainSnapshot" to it) })
        try {
            scanner.sync(wallet)
            assertTrue(scanner.isCurrent())
            return block(WalletPayments(device.wallet, scanner, light), device.wallet.records())
        } finally {
            scanner.close()
        }
    }

    private fun checkWalletUpdates(first: FileDevice, second: FileDevice) {
        val sender = PairedWalletJournal(first.wallet)
        val receiver = PairedWalletJournal(second.wallet)
        val id = "1".repeat(20)
        val session = "sessions/$id"
        val checkpoint = first.saved.copyDoc()
        sender.write(session, doc("note" to "synthetic native proposal"))
        val packet = sender.exportPacket()
        if (InstrumentationRegistry.getArguments().getString("webFileFixture") == "1") {
            val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
            val browser = doc("signPk" to second.wallet.local.getString("signPk"), "signSk" to second.wallet.local.getString("signSk"))
            val fixture = doc("packet" to packet, "device" to first.saved.copyDoc(), "browser" to browser, "id" to id)
            cache.resolve("synthetic-native-wallet-update.json").writeText(fixture.toString())
        }
        assertEquals(1, receiver.importPacket(packet))
        assertEquals(0, receiver.importPacket(packet))
        assertEquals("synthetic native proposal", receiver.snapshot().getValue(session).text("note"))
        val fork = PairedWalletJournal(FileDevice(checkpoint).wallet)
        fork.write(session, doc("note" to "conflicting synthetic proposal"))
        assertThrows(IllegalArgumentException::class.java) { receiver.importPacket(fork.exportPacket()) }
        assertEquals("synthetic native proposal", receiver.snapshot().getValue(session).text("note"))
        assertThrows(IllegalArgumentException::class.java) { receiver.write(session, doc("note" to "wrong writer")) }
        val malformed = packet.take(20) + (if (packet[20] == 'A') 'B' else 'A') + packet.drop(21)
        assertThrows(WalletFlowError::class.java) { receiver.importPacket(malformed) }
        receiver.write("$session/commits/2", doc("commitments" to "synthetic second commitment"))
        assertEquals(1, sender.importPacket(receiver.exportPacket()))
        sender.write(session, doc("status" to "signing"), merge = true)
        assertEquals(1, receiver.importPacket(sender.exportPacket()))
        assertEquals("synthetic native proposal", receiver.snapshot().getValue(session).text("note"))
        assertEquals("signing", receiver.snapshot().getValue(session).text("status"))
        assertEquals(0, receiver.importPacket(packet))
    }

    private suspend fun finish(first: FileDevice, second: FileDevice): Pair<Pair<SetupState, FileSetupProgress>,
        Pair<SetupState, FileSetupProgress>> {
        repeat(30) {
            first.files.advance()
            second.files.importPacket(first.files.exportPacket())
            val secondStep = second.files.advance()
            first.files.importPacket(second.files.exportPacket())
            val firstStep = first.files.advance()
            if (firstStep.second.solana?.privateIdentity != null && secondStep.second.solana?.privateIdentity != null) {
                assertNotNull(first.wallet.records().read("solfee/2", 2))
                return firstStep to secondStep
            }
        }
        error("The two-phone ceremony did not finish.")
    }

    private fun device(key: String, seat: Int, creator: String = ""): FileDevice {
        val (pub, secret) = SeatSigner.generate()
        val box = RustEngine.document("boxKeypair")
        val local = doc("uid" to randomBytes(16).hex(), "signerName" to "Synthetic device $seat",
            "signPk" to pub, "signSk" to secret, "boxPk" to box.getString("pk"), "boxSk" to box.getString("sk"),
            FileWalletSetup.storage to FileWalletSetup.enroll(creator))
        val group = RelayAuth.namespace(RelayAuth.credential(key))
        return FileDevice(doc("group" to group, "key" to key, "seat" to seat, "password" to "",
            "walletName" to "Synthetic two-phone wallet", "creating" to (seat == 1), "pins" to JSONObject(),
            "local" to local, "rules" to rules.writeTo(JSONObject()), "relayUrl" to WalletNetwork.defaultRelay))
    }

    private inner class FileDevice(record: JSONObject) {
        var saved = record
        val wallet = SharedWallet({ saved = it }, record, client, endpoint(WalletNetwork.defaultRelay))
        val files = checkNotNull(wallet.fileSetup)
    }
}
