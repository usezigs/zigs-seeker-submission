package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TorGroupRelayTest {
    private val relay = "https://relay.example.invalid/".toHttpUrl()
    private val secret = ByteArray(32) { it.toByte() }.base64Url()
    private val group = RelayAuth.namespace(RelayAuth.credential(secret))
    private val path = "groups/$group"
    private val groupUrl = "https://relay.example.invalid/api/tor-wallet/group/$group"
    private val chainUrl = "https://zcash-testnet.chainsafe.dev/cash.z.wallet.sdk.rpc.CompactTxStreamer/"

    @Test
    fun routesOnlyDedicatedGroupRequestsAndDirectTestnetChainRequests() {
        var connected = true
        val route = TorWalletRoute(torSocketClient(9050), relay) { connected }
        val groupRead = Request.Builder().url(groupUrl).header("X-Zigs-Wallet", "1").build()
        val directChain = Request.Builder().url(chainUrl + "SendTransaction").header("X-Grpc-Web", "1")
            .post("synthetic transaction".toRequestBody()).build()
        assertTrue(route.allows(groupRead))
        assertTrue(route.allows(directChain))
        assertFalse(route.allows(groupRead.newBuilder().url("https://relay.example.invalid/ws?g=$group").build()))
        assertFalse(route.allows(groupRead.newBuilder().url(groupUrl + "/SendTransaction").build()))
        assertFalse(route.allows(groupRead.newBuilder().url(groupUrl + "?extra=true").build()))
        assertFalse(route.allows(groupRead.newBuilder().removeHeader("X-Zigs-Wallet").build()))
        assertFalse(route.allows(directChain.newBuilder().url(chainUrl.replace("-testnet", "-mainnet") + "SendTransaction").build()))
        assertFalse(route.allows(directChain.newBuilder().url(groupUrl).build()))
        assertFalse(route.allows(directChain.newBuilder().header("Authorization", "synthetic").build()))
        val forbidden = groupRead.newBuilder().url("https://unrelated.example.invalid/").build()
        val error = assertThrows(IOException::class.java) { route.walletClient.newCall(forbidden).execute() }
        assertEquals("This service is unavailable in the Tor wallet.", error.message)
        connected = false
        val closed = assertThrows(IOException::class.java) { route.walletClient.newCall(groupRead).execute() }
        assertEquals("Reconnect the Tor wallet to continue.", closed.message)
    }

    @Test
    fun twoAdaptersExchangeOnlyEncryptedVersionedGroupRecords(): Unit = runBlocking {
        val state = Fixture(path, groupUrl)
        val route = TorWalletRoute(state.client(), relay) { true }
        WalletRelay(route.walletClient, relay, group, secret, "fixture", route).use { first ->
            WalletRelay(route.walletClient, relay, group, secret, "fixture", route).use { second ->
                first.awaitSnapshot()
                second.awaitSnapshot()
                first.write("", doc("name" to "Synthetic shared wallet"))
                assertEquals("Synthetic shared wallet", first.snapshot().getValue("").text("name"))
                withTimeout(12_000) {
                    while (second.snapshot()[""] == null) delay(100)
                }
                assertEquals("Synthetic shared wallet", second.snapshot().getValue("").text("name"))
                second.write("", doc("description" to "Synthetic change"), merge = true)
                assertEquals("Synthetic change", second.snapshot().getValue("").text("description"))
                assertTrue(second.acquire("seats/2", holder = "0".repeat(32)))
            }
        }
        assertEquals(listOf("register-writer", "set", "register-writer", "update", "acquire"), state.operations)
        assertEquals(listOf(0L, 1L), state.revisions)
        assertFalse(state.plaintextObserved)
    }

    @Test
    fun lostWriteResponseDisconnectsThenReadsCommittedSnapshot(): Unit = runBlocking {
        val state = Fixture(path, groupUrl)
        val route = TorWalletRoute(state.client(), relay) { true }
        WalletRelay(route.walletClient, relay, group, secret, "fixture", route).use { store ->
            store.awaitSnapshot()
            state.loseWriteResponse = true
            try {
                store.write("", doc("name" to "Synthetic shared wallet"))
                throw AssertionError("A dropped response cannot acknowledge a write.")
            } catch (_: WalletFlowError) {
                assertFalse(store.ready.value)
            }
            store.awaitSnapshot()
            assertEquals("Synthetic shared wallet", store.snapshot().getValue("").text("name"))
        }
        assertEquals(listOf("register-writer", "set"), state.operations)
    }

    @Test
    fun claimUsesWebTokenWithoutSendingTheTransactionId(): Unit = runBlocking {
        val state = Fixture(path, groupUrl)
        val route = TorWalletRoute(state.client(), relay) { true }
        val txid = "01".repeat(32)
        WalletRelay(route.walletClient, relay, group, secret, "fixture", route).use { first ->
            WalletRelay(route.walletClient, relay, group, secret, "fixture", route).use { second ->
                first.awaitSnapshot()
                second.awaitSnapshot()
                assertTrue(first.claimTorSubmission(txid))
                assertFalse(second.claimTorSubmission(txid))
            }
        }
        // Generated with the browser's HMAC-SHA256 claim input and these synthetic bytes.
        assertEquals(setOf("f7f891980a28d6ba936a81907b95350bfdbefb92939c51a346b3255e1025ccb2"), state.claims)
        assertEquals(listOf("register-writer", "claim-broadcast", "register-writer", "claim-broadcast"), state.operations)
    }

    @Test
    fun nativeSignersVerifyTheSameWalletThroughTheTorGroupProtocol() = runBlocking {
        verifyCeremony(TorWalletMode.Testnet)
    }

    @Test
    fun mainnetTorSignersVerifyZcashAndPrivateSolanaAndExportCombinedRecovery() = runBlocking {
        verifyCeremony(TorWalletMode.MainnetSetup)
    }

    @Test
    fun mainnetSetupRouteRefusesPaymentTrafficAndChecksTheAuthenticatedRelay(): Unit = runBlocking {
        val state = Fixture(path, groupUrl)
        val route = TorWalletRoute(state.client(), relay, TorWalletMode.MainnetSetup) { true }
        route.verifySetupRelay("fixture")
        val mainnetChain = chainUrl.replace("-testnet", "-mainnet")
        fun rpc(method: String) = Request.Builder().url(mainnetChain + method).header("X-Grpc-Web", "1")
            .post(ByteArray(5).toRequestBody()).build()
        assertTrue(route.allows(rpc("GetLightdInfo")))
        assertTrue(route.allows(rpc("GetLatestBlock")))
        assertFalse(route.allows(rpc("GetTransaction")))
        assertFalse(route.allows(rpc("GetBlockRange")))
        assertFalse(route.allows(rpc("SendTransaction")))
        assertFalse(route.allows(rpc("SendTransaction").newBuilder().url("https://api.mainnet-beta.solana.com/").build()))
        WalletRelay(route.walletClient, relay, group, secret, "fixture", route).use { store ->
            store.awaitSnapshot()
            store.write("soldkg1/1", doc("package" to "Synthetic setup"))
            assertEquals("Synthetic setup", store.snapshot().getValue("soldkg1/1").text("package"))
            try {
                store.write("sessions/example", doc("proposal" to "Synthetic payment"))
                throw AssertionError("A payment record was sent to the setup relay.")
            } catch (_: WalletFlowError) {
                assertFalse(store.ready.value)
            }
            store.awaitSnapshot()
            try {
                store.claimTorSubmission("01".repeat(32))
                throw AssertionError("A submission claim was sent to the setup relay.")
            } catch (_: WalletFlowError) {
                assertFalse(store.ready.value)
            }
        }
        assertEquals(listOf("register-writer", "set", "register-writer"), state.operations)
        assertTrue(torSetupDocument(path, "$path/soldkg2/1-2"))
        assertFalse(torSetupDocument(path, "$path/soldkg2/1-8"))
        assertFalse(torSetupDocument(path, "${path}0/soldkg2/1-2"))
    }

    private suspend fun verifyCeremony(mode: TorWalletMode) {
        val state = Fixture(path, groupUrl)
        val client = state.client()
        val route = TorWalletRoute(client, relay, mode) { true }
        val network = mode.network
        val devices = listOf(1, 0).map { seat ->
            val (publicKey, privateKey) = SeatSigner.generate()
            val box = RustEngine.document("boxKeypair")
            val local = doc("uid" to randomBytes(16).hex(), "signerName" to "Synthetic signer $seat", "version" to 3,
                "signPk" to publicKey, "signSk" to privateKey, "boxPk" to box.getString("pk"), "boxSk" to box.getString("sk"))
            val saved = doc("group" to group, "key" to secret, "seat" to seat, "creating" to (seat == 1),
                "walletName" to "Synthetic shared wallet", "password" to "fixture", "pins" to JSONObject(),
                "rules" to WalletRules(2, 2, network).writeTo(JSONObject()), "local" to local)
            SharedWallet({}, saved, client, relay, route, "fixture")
        }
        try {
            val setups = devices.map { WalletSetup(it) { 4_500_001L } }
            devices.forEach { it.relay.awaitSnapshot() }
            val steps = withTimeout(60_000) {
                var steps: List<SetupState>
                do {
                    steps = devices.zip(setups).map { (wallet, ceremony) -> ceremony.advance(wallet.records()) }
                    if (steps.all { it.canConfirm }) {
                        assertEquals(steps[0].number, steps[1].number)
                        devices.zip(setups).forEach { (wallet, ceremony) ->
                            ceremony.confirm(checkNotNull(steps[0].number), wallet.records())
                        }
                    }
                    if (steps.any { it.wallet == null }) delay(200)
                } while (steps.any { it.wallet == null })
                steps
            }
            val addresses = steps.map { checkNotNull(it.wallet?.text("address")) }
            assertEquals(addresses[0], addresses[1])
            assertTrue(addresses[0].startsWith(network.addressPrefix))
            if (mode == TorWalletMode.MainnetSetup) {
                val privateSetups = devices.map { SolanaSetup(it, SolanaSetupMode.PrivateMainnet) }
                privateSetups[0].enable(devices[0].records())
                withTimeout(12_000) {
                    while (devices[1].records().read("solstart/1", 1) == null) delay(150)
                }
                privateSetups[1].enable(devices[1].records())
                val verified = withTimeout(60_000) {
                    var states: List<SolanaSetupState>
                    do {
                        states = devices.zip(privateSetups).map { (wallet, ceremony) -> ceremony.advance(wallet.records()) }
                        if (states.any { it.privateIdentity == null }) delay(200)
                    } while (states.any { it.privateIdentity == null })
                    states.map { checkNotNull(it.privateIdentity) }
                }
                assertEquals(verified[0].address, verified[1].address)
                assertEquals(SolanaSetupMode.PrivateMainnet, verified[0].mode)
                val passphrase = "synthetic-only-recovery"
                val exported = RecoveryFile.export(devices[0], checkNotNull(steps[0].wallet), passphrase)
                val opened = RecoveryFile.open(exported.content, passphrase)
                assertEquals("zigs-device-backup", opened.text("kind"))
                assertEquals(SolanaSetupMode.PrivateMainnet.label, opened.getJSONObject("solana").text("cluster"))
                assertEquals(setOf(BackupChain.Zcash, BackupChain.Solana), exported.evidence?.fingerprints?.keys)
                assertTrue(state.claims.isEmpty())
            }
        } finally {
            devices.forEach { it.relay.close() }
        }
        assertFalse(state.plaintextObserved)
    }

    private class Fixture(private val path: String, private val groupUrl: String) {
        var plaintextObserved = false
            private set
        val operations = CopyOnWriteArrayList<String>()
        val revisions = CopyOnWriteArrayList<Long>()
        val claims = mutableSetOf<String>()
        @Volatile var loseWriteResponse = false
        private val records = mutableMapOf<String, JSONObject>()
        private val versions = mutableMapOf<String, Long>()

        fun client() = torSocketClient(9050).newBuilder().addInterceptor { exchange ->
            val request = exchange.request()
            assertEquals("1", request.header("X-Zigs-Wallet"))
            assertEquals("Basic " + "zigs:fixture".encodeToByteArray().base64(), request.header("Authorization"))
            val response = when {
                request.url.encodedPath == "/api/tor-wallet/ready" -> {
                    assertEquals("GET", request.method)
                    doc("network" to "mainnet", "setup" to true)
                }
                request.method == "GET" -> {
                    assertEquals(groupUrl, request.url.toString())
                    snapshot()
                }
                else -> {
                    assertEquals(groupUrl, request.url.toString())
                    assertEquals("POST", request.method)
                    val body = Buffer()
                    checkNotNull(request.body).writeTo(body)
                    command(body.readUtf8())
                }
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(response.toString().toResponseBody()).build()
        }.build()

        @Synchronized
        private fun snapshot() = doc("docs" to JSONArray().apply {
            records.forEach { (path, value) -> put(doc("path" to path, "data" to value)) }
        }, "versions" to JSONObject(versions), "writeAuth" to 1)

        @Synchronized
        private fun command(raw: String): JSONObject {
            plaintextObserved = plaintextObserved || raw.contains("Synthetic")
            val envelope = JSONObject(raw)
            assertFalse(envelope.has("rid"))
            if (envelope.text("op") == "register-writer") {
                operations += "register-writer"
                assertTrue(Regex("[a-f0-9]{64}").matches(envelope.getString("writeKey")))
                return doc("ok" to true)
            }
            assertEquals("authorized", envelope.getString("op"))
            val signed = JSONObject(envelope.getString("body"))
            val op = signed.getString("op")
            operations += op
            if (op == "claim-broadcast") {
                assertEquals(setOf("op", "token"), signed.keys().asSequence().toSet())
                return doc("ok" to true, "claimed" to claims.add(signed.getString("token")))
            }
            val target = signed.getString("path")
            assertTrue(target == path || target.startsWith("$path/"))
            if (op == "acquire") return doc("ok" to true, "result" to doc("acquired" to true))
            val revision = signed.getLong("revision")
            val version = versions[target] ?: 0L
            revisions += revision
            assertEquals(version, revision)
            val change = signed.getJSONObject("data")
            val value = if (op == "set") change else (records[target]?.copyDoc() ?: JSONObject())
                .apply { change.keys().forEach { put(it, change.get(it)) } }
            records[target] = value
            versions[target] = version + 1
            if (loseWriteResponse) {
                loseWriteResponse = false
                throw IOException("Synthetic lost acknowledgment.")
            }
            return doc("ok" to true, "doc" to doc("path" to target, "data" to value, "revision" to version + 1))
        }
    }
}
