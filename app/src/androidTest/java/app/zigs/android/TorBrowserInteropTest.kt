package app.zigs.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TorBrowserInteropTest {
    private val loopback = "http://127.0.0.1:18829"
    private val local = OkHttpClient.Builder().followRedirects(false).build()

    @Test
    fun androidJoinsBrowserMainnetTorSetup(): Unit = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("torBrowserFixture") == "1")
        val fixture = control("fixture")
        val invite = parseWalletInvite(fixture.getString("invite"))
        validateNamespace(invite)
        val relay = torRelayOrigin(checkNotNull(invite.relay))
        val password = fixture.getString("password")
        lateinit var route: TorWalletRoute
        val client = torSocketClient(9050).newBuilder().addInterceptor { exchange ->
            val request = exchange.request()
            check(route.allows(request))
            val forwarded = request.newBuilder().url(loopback + request.url.encodedPath).build()
            local.newCall(forwarded).execute().newBuilder().request(request).build()
        }.build()
        route = TorWalletRoute(client, relay, TorWalletMode.MainnetSetup) { true }
        route.verifySetupRelay(password)

        val (publicKey, privateKey) = SeatSigner.generate()
        val box = RustEngine.document("boxKeypair")
        val signer = doc("uid" to randomBytes(16).hex(), "signerName" to "Synthetic Android signer", "version" to 3,
            "signPk" to publicKey, "signSk" to privateKey, "boxPk" to box.getString("pk"), "boxSk" to box.getString("sk"))
        val rules = WalletRules(2, 2, WalletNetwork.Mainnet)
        val saved = doc("group" to invite.group, "key" to invite.secret, "seat" to 0, "creating" to false,
            "walletName" to "Synthetic shared wallet", "password" to "", "pins" to JSONObject(),
            "rules" to rules.writeTo(JSONObject()), "local" to signer)
        val device = SharedWallet({}, saved, client, relay, route, password)
        try {
            device.relay.awaitSnapshot()
            val wallet = verifyZcash(device)
            val solana = verifySolana(device)
            val record = checkNotNull(device.records().read("soldone/1", 1))
            assertEquals("solana-mainnet:" + record.getString("pdaAddress"), solana.address)
            control("result", doc("address" to wallet.getString("address"),
                "cluster" to solana.mode.label, "pda" to record.getString("pda"), "solanaAddress" to solana.address))
        } finally {
            device.relay.close()
        }
    }

    private suspend fun verifyZcash(device: SharedWallet): JSONObject = withTimeout(100_000) {
        val setup = WalletSetup(device) { 3_000_000L }
        var compared = false
        var state: SetupState
        do {
            state = setup.advance(device.records())
            if (state.canConfirm && !compared) {
                val number = checkNotNull(state.number)
                control("safety", doc("number" to number.filter(Char::isDigit)))
                while (control("safety").opt("approved") != true) delay(150)
                setup.confirm(number, device.records())
                compared = true
            }
            if (state.wallet == null) delay(200)
        } while (state.wallet == null)
        check(compared)
        checkNotNull(state.wallet)
    }

    private suspend fun verifySolana(device: SharedWallet): PrivateSolanaIdentity = withTimeout(100_000) {
        val mode = SolanaSetupMode.PrivateMainnet
        val setup = SolanaSetup(device, mode)
        while (device.records().read("solstart/1", 1)?.text("cluster") != mode.label) delay(200)
        setup.enable(device.records())
        var state: SolanaSetupState
        do {
            state = setup.advance(device.records())
            if (state.privateIdentity == null) delay(200)
        } while (state.privateIdentity == null)
        checkNotNull(state.privateIdentity)
    }

    private fun control(path: String, data: JSONObject? = null): JSONObject {
        val request = Request.Builder().url("$loopback/$path").apply {
            if (data != null) post(data.toString().toRequestBody())
        }.build()
        return local.newCall(request).execute().use {
            check(it.isSuccessful) { "The local browser fixture rejected $path." }
            JSONObject(checkNotNull(it.body).string())
        }
    }
}
