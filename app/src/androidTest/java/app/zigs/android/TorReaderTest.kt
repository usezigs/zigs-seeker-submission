package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TorReaderTest {
    @Test
    fun pairedSolanaProviderPinsMainnetReadsAndRejectsOtherRequests() {
        fun rpc(path: String, method: String, params: JSONArray = JSONArray()): Request {
            val body = doc("jsonrpc" to "2.0", "id" to 1, "method" to method, "params" to params).toString()
                .toRequestBody("application/json".toMediaType())
            return Request.Builder().url("https://mainnet.helius-rpc.com$path").post(body).build()
        }
        val genesis = rpc("/", "getGenesisHash")
        val history = "getEncryptedUtxosByTags"
        assertEquals("/", PairedSolanaRoute.providerPath(genesis))
        assertEquals("/v1/spr/$history", PairedSolanaRoute.providerPath(rpc("/v1/spr", history)))
        assertNull(PairedSolanaRoute.providerPath(rpc("/", history)))
        assertNull(PairedSolanaRoute.providerPath(rpc("/v1/spr", "getGenesisHash")))
        assertNull(PairedSolanaRoute.providerPath(rpc("/", "sendTransaction")))
        assertNull(PairedSolanaRoute.providerPath(rpc("/", "simulateTransaction")))
        assertNull(PairedSolanaRoute.providerPath(rpc("/?api-key=untrusted", "getGenesisHash")))
        assertNull(PairedSolanaRoute.providerPath(genesis.newBuilder().url("https://relay.example.invalid/").build()))
        assertNull(PairedSolanaRoute.providerPath(genesis.newBuilder().header("Authorization", "synthetic").build()))
        assertFalse(PairedSolanaRoute.validKey("spaces disallowed"))
        val unsigned = ByteArray(104).apply {
            this[0] = 0x81.toByte()
            this[1] = 1
        }
        val signed = unsigned.copyOf().apply { this[103] = 1 }
        val submit = doc("encoding" to "base64")
        val tx = rpc("/", "sendTransaction", JSONArray().put(signed.base64()).put(submit))
        assertNull(PairedSolanaRoute.providerPath(tx))
        assertEquals("/", PairedSolanaRoute.providerPath(tx, programsVerified = true))
        val skip = rpc("/", "sendTransaction", JSONArray().put(signed.base64()).put(submit.put("skipPreflight", true)))
        assertNull(PairedSolanaRoute.providerPath(skip, programsVerified = true))
        val unsignedSend = rpc("/", "sendTransaction", JSONArray().put(unsigned.base64()).put(doc("encoding" to "base64")))
        assertNull(PairedSolanaRoute.providerPath(unsignedSend, programsVerified = true))
        val opts = doc("encoding" to "base64", "sigVerify" to false, "replaceRecentBlockhash" to false)
        val quote = rpc("/", "simulateTransaction", JSONArray().put(unsigned.base64()).put(opts))
        assertEquals("/", PairedSolanaRoute.providerPath(quote, programsVerified = true))
    }

    @Test
    fun pairedWalletRouteOnlyPermitsScopedMainnetRequests() {
        val main = WalletNetwork.Mainnet.defaultChain + "cash.z.wallet.sdk.rpc.CompactTxStreamer/"
        val send = Request.Builder().url(main + "SendTransaction").header("X-Grpc-Web", "1")
            .post(ByteArray(5).toRequestBody()).build()
        assertTrue(PairedZcashRoute.permits(send))
        assertTrue(PairedZcashRoute.permits(send.newBuilder().url(main + "GetBlockRange").build()))
        assertTrue(PairedZcashRoute.permits(send.newBuilder().url(main + "GetMempoolTx").build()))
        assertFalse(PairedZcashRoute.permits(send.newBuilder().url(main + "GetMempoolTx?wallet=example").build()))
        assertFalse(PairedZcashRoute.permits(send.newBuilder().url(main + "GetAddressUtxos").build()))
        assertFalse(PairedZcashRoute.permits(send.newBuilder().url(main + "GetLatestBlock?group=test").build()))
        assertFalse(PairedZcashRoute.permits(send.newBuilder().url("https://relay.example.invalid/").build()))
        assertFalse(PairedZcashRoute.permits(send.newBuilder().header("Cookie", "sample=synthetic").build()))
        assertFalse(PairedZcashRoute.permits(send.newBuilder().header("Authorization", "Bearer synthetic").build()))
        assertFalse(PairedZcashRoute.permits(send.newBuilder().get().build()))
        val client = torSocketClient(9050)
        var terminalCalls = 0
        val disconnected = client.newBuilder().addNetworkInterceptor { chain ->
            terminalCalls++
            chain.proceed(chain.request())
        }.build()
        assertThrows(IOException::class.java) { PairedZcashRoute(disconnected) { false }.lightWallet.height() }
        assertEquals(0, terminalCalls)
    }

    @Test
    fun socksRouteForwardsTheHostnameAndStopsWhenTheProxyRefuses() {
        val localhost = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val worker = Executors.newSingleThreadExecutor()
        try {
            ServerSocket(0, 1, localhost).use { server ->
                server.soTimeout = 5_000
                val destination = worker.submit<String> {
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val input = DataInputStream(socket.getInputStream())
                        val out = socket.getOutputStream()
                        assertEquals(5, input.readUnsignedByte())
                        val methods = input.readNBytes(input.readUnsignedByte())
                        assertTrue(0.toByte() in methods)
                        out.write(byteArrayOf(5, 0))
                        out.flush()
                        assertEquals(5, input.readUnsignedByte())
                        assertEquals(1, input.readUnsignedByte())
                        assertEquals(0, input.readUnsignedByte())
                        assertEquals(3, input.readUnsignedByte())
                        val domain = input.readNBytes(input.readUnsignedByte()).decodeToString()
                        assertEquals(443, input.readUnsignedShort())
                        out.write(byteArrayOf(5, 4, 0, 1, 0, 0, 0, 0, 0, 0))
                        out.flush()
                        domain
                    }
                }
                val client = torSocketClient(server.localPort)
                val request = Request.Builder().url("https://tor-only.example.invalid/").build()
                assertThrows(IOException::class.java) { client.newCall(request).execute() }
                assertEquals("tor-only.example.invalid", destination.get(5, TimeUnit.SECONDS))
                assertNull(client.cache)
            }
        } finally {
            worker.shutdownNow()
        }
    }

    @Test
    fun controlReplyAcceptsOnlyOneIpv4LoopbackListener() {
        assertEquals(54321, socksListener("\"127.0.0.1:54321\""))
        assertNull(socksListener("\"0.0.0.0:9050\""))
        assertNull(socksListener("\"127.0.0.1:9050\" \"127.0.0.1:9051\""))
        assertNull(socksListener("\"127.0.0.1:99999\""))
    }

    @Test
    fun unverifiedExitStopsBeforeAnyWalletServiceRequest() {
        val hosts = mutableListOf<String>()
        val steps = mutableListOf<TorCheckStep>()
        val client = torSocketClient(9050).newBuilder().addInterceptor { chain ->
            hosts += chain.request().url.host
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"IsTor":false}""".toResponseBody()).build()
        }.build()
        assertThrows(WalletFlowError::class.java) {
            runBlocking { verifyTorRoute(client, WalletNetwork.Testnet, steps::add) }
        }
        assertEquals(listOf(TorCheckStep.Exit), steps)
        assertEquals(listOf("check.torproject.org"), hosts)
    }

    @Test
    fun mainnetSolanaRetriesAnUnavailableProviderButRejectsWrongGenesis() {
        val hosts = mutableListOf<String>()
        val mainnetGenesis = "5eykt4UsFv8P8NJdTREpY1vzqKqZKvdpKuc147dw2N9d"
        fun rpc(firstStatus: Int, firstGenesis: String) = torSocketClient(9050).newBuilder().addInterceptor { exchange ->
            val request = exchange.request()
            hosts += request.url.host
            val first = request.url.host == "api.mainnet-beta.solana.com"
            val genesis = if (first) firstGenesis else mainnetGenesis
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (first) firstStatus else 200).message("Synthetic")
                .body("""{"jsonrpc":"2.0","id":1,"result":"$genesis"}""".toResponseBody()).build()
        }.build()
        verifyTorMainnetSolana(rpc(503, mainnetGenesis))
        assertEquals(listOf("api.mainnet-beta.solana.com", "solana-rpc.publicnode.com"), hosts)
        hosts.clear()
        assertThrows(IllegalArgumentException::class.java) {
            verifyTorMainnetSolana(rpc(200, SolanaEngine.document("publicConfig", "devnet").getString("genesis")))
        }
        assertEquals(listOf("api.mainnet-beta.solana.com"), hosts)
    }

    @Test
    fun liveReadOnlyTorCheck() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveTorRoute") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val steps = mutableListOf<TorCheckStep>()
        try {
            val route = TorReader(context).use { it.check(WalletNetwork.Testnet, steps::add) }
            assertEquals(WalletNetwork.Testnet, route.network)
            assertTrue(route.zcashHeight > 0)
        } finally {
            println("Tor check reached ${steps.lastOrNull()?.name ?: "start"}")
        }
    }

    @Test
    fun liveWalletRouteChecksTestnetAndFailsClosedAfterDisconnect() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveTorRoute") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val steps = mutableListOf<TorCheckStep>()
        val isolatedRelay = "https://relay.example.invalid/".toHttpUrl()
        val chain = WalletNetwork.Testnet.defaultChain.toHttpUrl()
        val walletRoute = TorReader(context).use { it.openWallet(isolatedRelay, TorWalletMode.Testnet, "", steps::add) }
        assertEquals(listOf(TorCheckStep.Connect, TorCheckStep.Exit, TorCheckStep.Zcash), steps)
        val error = assertThrows(IOException::class.java) {
            LightWallet(walletRoute.walletClient, chain, WalletNetwork.Testnet).height()
        }
        assertEquals("Reconnect the Tor wallet to continue.", error.message)
    }

    @Test
    fun livePairedWalletChecksMainnetAndClosesItsChainRoute() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveTorRoute") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val steps = mutableListOf<TorCheckStep>()
        val route = TorReader(context).use {
            it.openPairedZcash(steps::add).also { scoped ->
                val birthday = FileWalletSetup.birthday
                assertTrue(scoped.lightWallet.height() >= birthday)
                assertTrue(scoped.lightWallet.tree(birthday - 1).isNotBlank())
                assertEquals(2, scoped.lightWallet.blocks(birthday, birthday + 1).size)
            }
        }
        assertEquals(listOf(TorCheckStep.Connect, TorCheckStep.Exit, TorCheckStep.Zcash), steps)
        assertFalse(route.active())
        assertThrows(IOException::class.java) { route.lightWallet.height() }
        Unit
    }

    @Test
    fun businessTorReadSignsOneGetAndRejectsEverythingElse() {
        val identity = BusinessIdentity.create()
        val scope = "a".repeat(32)
        val nonce = "b".repeat(32)
        val now = 1_800_000_000_000L
        val origin = checkNotNull(businessTorReaderOrigin("https://wallet.example.invalid/path?x=1#y"))
        assertEquals("https://wallet.example.invalid/", origin.toString())
        for (blocked in listOf("http://wallet.example.invalid/", "https://localhost/", "https://app.localhost/",
            "https://127.0.0.1/", "https://[::1]/", "not a url")) assertNull(businessTorReaderOrigin(blocked))

        val request = businessAccessCountRequest(origin, identity, scope, now, nonce)
        assertEquals("GET", request.method)
        assertNull(request.body)
        assertEquals("https://wallet.example.invalid/api/business/$scope/access-count", request.url.toString())
        assertEquals(setOf("x-zigs-key", "x-zigs-time", "x-zigs-nonce", "x-zigs-signature"),
            request.headers.names().map { it.lowercase() }.toSet())
        val emptyBody = MessageDigest.getInstance("SHA-256").digest("\"\"".encodeToByteArray()).hex()
        val signed = "[\"zigs-business-v1\",\"GET\",\"/api/business/$scope/access-count\",$now,\"$nonce\",\"$emptyBody\"]"
        assertTrue(SeatSigner.verifyText(signed, checkNotNull(request.header("x-zigs-signature")), identity.publicKey))
        assertTrue(businessTorReadable(request))
        val json = "application/json".toMediaType()
        val rejected = listOf(
            request.newBuilder().post("{}".toRequestBody(json)).build(),
            request.newBuilder().head().build(),
            request.newBuilder().url(request.url.newBuilder().encodedPath("/api/business/$scope/commands").build()).build(),
            request.newBuilder().url(request.url.newBuilder().query("type=business.snapshot").build()).build(),
            request.newBuilder().url(request.url.newBuilder().scheme("http").build()).build(),
            request.newBuilder().header("Authorization", "Basic synthetic").build(),
            request.newBuilder().header("Cookie", "zigs=synthetic").build(),
            request.newBuilder().removeHeader("x-zigs-signature").build(),
        )
        for (item in rejected) {
            assertFalse(businessTorReadable(item))
            assertThrows(BusinessTorReadError::class.java) { readBusinessAccessCount(torSocketClient(9), item) }
        }
        assertThrows(IllegalArgumentException::class.java) { businessAccessCountRequest(origin, identity, "../x", now, nonce) }

        fun reply(code: Int, body: String) = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(code).message("synthetic").body(body.toResponseBody(json)).build()
        assertEquals(2, businessAccessCount(reply(200, "{\"assignedWalletCount\":2}")))
        assertEquals(0, businessAccessCount(reply(200, "{\"assignedWalletCount\":0}")))
        for (body in listOf("{\"assignedWalletCount\":-1}", "{\"assignedWalletCount\":1.5}",
            "{\"assignedWalletCount\":\"2\"}", "{}", "[]", "{\"assignedWalletCount\":9007199254740993}",
            "{\"assignedWalletCount\":2,\"pad\":\"" + "x".repeat(5000) + "\"}")) {
            assertThrows(BusinessTorReadError::class.java) { businessAccessCount(reply(200, body)) }
        }
        assertEquals("This service does not offer Business reads through Tor.", assertThrows(BusinessTorReadError::class.java) {
            businessAccessCount(reply(404, "{\"error\":\"disabled\"}"))
        }.message)
        assertEquals("This Business identity no longer has access.", assertThrows(BusinessTorReadError::class.java) {
            businessAccessCount(reply(403, "{}"))
        }.message)

        assertEquals(BusinessTorStep.Connect, businessTorStep(TorCheckStep.Connect))
        assertEquals(BusinessTorStep.Exit, businessTorStep(TorCheckStep.Exit))
        assertEquals(BusinessTorStep.Read, businessTorStep(null))
        assertEquals("Your Business identity has access to 1 assigned wallet.", businessAccessSummary(1))
        assertEquals("Your Business identity has access to 3 assigned wallets.", businessAccessSummary(3))
        assertEquals("Zigs could not complete this step: Verify Tor exit.",
            businessTorFailure(IOException("synthetic"), BusinessTorStep.Exit))
        assertEquals("Reopen the reader from the unlocked Business treasury.",
            businessTorFailure(WalletFlowError("Reopen the reader from the unlocked Business treasury."), BusinessTorStep.Read))
    }
}
