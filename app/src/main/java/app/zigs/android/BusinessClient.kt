package app.zigs.android

import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

internal val businessIdPattern = Regex("[a-f0-9]{32}")
internal val businessKeyPattern = Regex("[a-f0-9]{64}")
private const val businessPurpose = "zigs-business-v1"

internal class BusinessIdentity(val publicKey: String, private val secret: String) {
    fun sign(text: String): String = SeatSigner.signText(text, secret)

    fun encode(): JSONObject = doc("purpose" to businessPurpose, "signPk" to publicKey, "signSk" to secret)

    companion object {
        fun create(): BusinessIdentity = SeatSigner.generate().let { (key, secret) -> BusinessIdentity(key, secret) }

        fun read(value: JSONObject): BusinessIdentity {
            val key = value.getString("signPk")
            val identity = BusinessIdentity(key, value.getString("signSk"))
            require(value.text("purpose") == businessPurpose && businessKeyPattern.matches(key) &&
                SeatSigner.verifyText("zigs/business-access-key-check/v1", identity.sign("zigs/business-access-key-check/v1"), key)) {
                "The file does not contain a matching Business identity."
            }
            return identity
        }
    }
}

internal data class BusinessCreation(val id: String, val label: String)
internal data class PendingBusinessInvite(val scope: String, val operation: String, val terms: String)

internal data class BusinessProfile(
    val identity: BusinessIdentity, val businesses: List<String> = emptyList(), val creation: BusinessCreation? = null,
    val invite: PendingBusinessInvite? = null,
    val invoices: List<BusinessInvoice> = emptyList(),
    val recipientChanges: List<BusinessRecipientChange> = emptyList(),
    val batchChanges: List<BusinessBatchChange> = emptyList(),
    val scheduleChanges: List<BusinessScheduleChange> = emptyList(),
    val expenseChanges: List<BusinessExpenseChange> = emptyList(),
) {
    fun withBusiness(id: String) = copy(businesses = (businesses + id).distinct())

    fun invoiceHistory(scope: String): List<BusinessInvoice> =
        invoices.filter { it.terms.scope == scope }.sortedByDescending { it.terms.createdAt }

    fun recordInvoice(invoice: BusinessInvoice) =
        copy(invoices = invoices.filterNot { it.id == invoice.id && it.terms.scope == invoice.terms.scope } + invoice)

    fun recipientChange(business: String, wallet: String): BusinessRecipientChange? =
        recipientChanges.firstOrNull { it.business == business && it.wallet == wallet }

    fun clearRecipientChange(change: BusinessRecipientChange) =
        copy(recipientChanges = recipientChanges.filterNot { it.business == change.business && it.wallet == change.wallet })

    fun withRecipientChange(change: BusinessRecipientChange) =
        copy(recipientChanges = clearRecipientChange(change).recipientChanges + change)

    fun batchChange(business: String, wallet: String, section: BusinessSection): BusinessBatchChange? =
        batchChanges.firstOrNull { it.business == business && it.wallet == wallet &&
            (it.kind == BusinessBatchKind.Payroll) == (section == BusinessSection.Payroll) }

    fun withoutBatchChange(change: BusinessBatchChange) = copy(batchChanges = batchChanges.filterNot {
        it.business == change.business && it.wallet == change.wallet &&
            (it.kind == BusinessBatchKind.Payroll) == (change.kind == BusinessBatchKind.Payroll)
    })

    fun withBatchChange(change: BusinessBatchChange) =
        copy(batchChanges = withoutBatchChange(change).batchChanges + change)

    fun scheduleChange(business: String, wallet: String): BusinessScheduleChange? =
        scheduleChanges.firstOrNull { it.business == business && it.wallet == wallet }

    fun withoutScheduleChange(change: BusinessScheduleChange) = copy(scheduleChanges = scheduleChanges - change)

    fun withScheduleChange(change: BusinessScheduleChange) =
        copy(scheduleChanges = scheduleChanges.filterNot { it.business == change.business && it.wallet == change.wallet } + change)

    fun expenseChange(business: String, wallet: String): BusinessExpenseChange? =
        expenseChanges.firstOrNull { it.business == business && it.wallet == wallet }

    fun withoutExpenseChange(change: BusinessExpenseChange) = copy(expenseChanges = expenseChanges - change)

    fun withExpenseChange(change: BusinessExpenseChange) =
        copy(expenseChanges = expenseChanges.filterNot { it.business == change.business && it.wallet == change.wallet } + change)

    fun encode(): JSONObject = backupProfile().apply {
        creation?.let { put("creation", doc("id" to it.id, "label" to it.label)) }
        invite?.let { put("invite", doc("scope" to it.scope, "operation" to it.operation, "terms" to it.terms)) }
        if (invoices.isNotEmpty()) put("invoices", JSONArray(invoices.map(BusinessInvoice::store)))
        if (recipientChanges.isNotEmpty()) put("recipientChanges", JSONArray(recipientChanges.map(BusinessRecipientChange::store)))
        if (batchChanges.isNotEmpty()) put("batchChanges", JSONArray(batchChanges.map(BusinessBatchChange::encode)))
        if (scheduleChanges.isNotEmpty()) put("scheduleChanges", JSONArray(scheduleChanges.map(BusinessScheduleChange::encode)))
        if (expenseChanges.isNotEmpty()) put("expenseChanges", JSONArray(expenseChanges.map(BusinessExpenseChange::encode)))
    }

    private fun backupProfile(): JSONObject = doc("version" to 1, "identity" to identity.encode(),
        "businesses" to JSONArray(businesses.map { doc("id" to it) }))

    fun backup(passphrase: String): RecoveryExport {
        require(passphrase.length >= 12) { "Choose a passphrase with at least 12 characters." }
        val body = doc("kind" to "zigs-business-access", "version" to 1, "profile" to backupProfile())
        return RecoveryExport(RustEngine.call("backupSeal", passphrase, body.toString()))
    }

    companion object {
        fun read(value: JSONObject): BusinessProfile {
            require(value.whole("version") == 1L)
            val ids = value.getJSONArray("businesses").documents().map { it.getString("id") }
            require(ids.all(businessIdPattern::matches))
            val attempt = value.optJSONObject("creation")?.let {
                val id = it.getString("id")
                val label = it.getString("label")
                require(businessIdPattern.matches(id) && label.length in 1..80)
                BusinessCreation(id, label)
            }
            val invitation = value.optJSONObject("invite")?.let {
                val scope = it.getString("scope")
                val operation = it.getString("operation")
                require(businessIdPattern.matches(scope) && businessIdPattern.matches(operation))
                PendingBusinessInvite(scope, operation, it.getString("terms"))
            }
            val invoices = value.optJSONArray("invoices")?.documents()?.map { row ->
                val scope = row.getJSONObject("binding").getString("businessId")
                require(scope in ids)
                BusinessInvoice.read(row, scope).copy(receiptStarted = row.opt("receiptStarted") == true)
            }.orEmpty()
            val changes = value.optJSONArray("recipientChanges")?.documents()?.map(BusinessRecipientChange::read).orEmpty()
            val batches = value.optJSONArray("batchChanges")?.documents()?.map(BusinessBatchChange::read).orEmpty()
            val schedules = value.optJSONArray("scheduleChanges")?.documents()?.map(BusinessScheduleChange::read).orEmpty()
            val expenses = value.optJSONArray("expenseChanges")?.documents()?.map(BusinessExpenseChange::read).orEmpty()
            require(changes.all { it.business in ids })
            require(batches.all { it.business in ids })
            require(schedules.all { it.business in ids })
            require(expenses.all { it.business in ids })
            return BusinessProfile(BusinessIdentity.read(value.getJSONObject("identity")), ids.distinct(), attempt, invitation,
                invoices, changes, batches, schedules, expenses)
        }

        fun restore(backup: JSONObject, previous: BusinessProfile?): BusinessProfile {
            require(backup.text("kind") == "zigs-business-access" && backup.whole("version") == 1L) {
                "Choose an encrypted Business access file."
            }
            val incoming = read(backup.getJSONObject("profile").copyDoc().apply {
                remove("creation")
                remove("invite")
                remove("invoices")
                remove("recipientChanges")
                remove("batchChanges")
                remove("scheduleChanges")
                remove("expenseChanges")
            })
            require(previous == null || previous.identity.publicKey == incoming.identity.publicKey) {
                "This device already holds a different Business identity for this connection."
            }
            return (previous ?: incoming).copy(
                businesses = (previous?.businesses.orEmpty() + incoming.businesses).distinct())
        }
    }
}

internal class BusinessServiceError(val code: String, val status: Int, message: String) : IllegalStateException(message)

internal class BusinessClient(client: OkHttpClient, server: HttpUrl, private val gatePassword: String = "") {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val root = server.newBuilder().encodedPath("/").query(null).fragment(null).build()
    val origin: String get() = root.toString()

    suspend fun available(): Boolean {
        return try {
            campaign()
            true
        } catch (error: BusinessServiceError) {
            if (error.code == "plans_unavailable" || error.status == 404) false else throw error
        }
    }

    // A devnet service rejects any other method on its read-only access route before checking
    // a signature. Other services answer that the route is disabled. The probe carries no gate
    // password, like the Tor read, so a password-gated service does not offer the reader.
    suspend fun torAccessOffered(scope: String): Boolean {
        require(businessIdPattern.matches(scope))
        val request = Request.Builder().url(checkNotNull(root.resolve("/api/business/$scope/access-count")))
            .cacheControl(uncached).head().build()
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resume(false)
                override fun onResponse(call: Call, response: Response) = response.use { continuation.resume(it.code == 405) }
            })
        }
    }

    suspend fun campaign(): JSONObject = response(gated("/api/plans/campaign").get().build())

    suspend fun command(identity: BusinessIdentity, businessId: String, fields: JSONObject): JSONObject {
        val limit = if (fields.text("type") == "export.download") 8 * responseLimit else responseLimit
        return response(signedCommand(identity, businessId, fields), limit)
    }

    suspend fun toolPlansEnabled(): Boolean = try {
        response(gated("/api/plans/campaign").get().build())
        true
    } catch (error: BusinessServiceError) {
        if (error.code == "plans_unavailable") false else throw error
    }

    suspend fun walletPro(identity: BusinessIdentity, walletId: String): JSONObject {
        require(walletIdPattern.matches(walletId))
        return planCommand(identity, doc("type" to "pro.status", "walletId" to walletId))
    }

    suspend fun planCommand(identity: BusinessIdentity, fields: JSONObject): JSONObject =
        response(sign(identity, "/api/plans/commands", fields, nowMillis(), randomBytes(16).hex()))

    internal fun signedCommand(identity: BusinessIdentity, businessId: String, fields: JSONObject,
        now: Long = nowMillis(), nonce: String = randomBytes(16).hex()): Request {
        require(businessIdPattern.matches(businessId) && businessIdPattern.matches(nonce))
        val path = "/api/business/$businessId/commands"
        return sign(identity, path, fields, now, nonce)
    }

    private fun sign(identity: BusinessIdentity, path: String, fields: JSONObject, now: Long, nonce: String): Request {
        val body = fields.toString()
        val bodyHash = MessageDigest.getInstance("SHA-256").digest(jsonText(JSONObject.quote(body)).encodeToByteArray()).hex()
        val signed = JSONArray().put(businessPurpose).put("POST").put(path).put(now).put(nonce).put(bodyHash)
        return gated(path).post(body.toRequestBody(json))
            .header("Content-Type", "application/json")
            .header("x-zigs-key", identity.publicKey).header("x-zigs-time", now.toString())
            .header("x-zigs-nonce", nonce).header("x-zigs-signature", identity.sign(jsonText(signed.toString())))
            .build()
    }

    fun accepts(link: BusinessInvitation): Boolean = link.origin == null || link.origin == origin

    fun invitation(scope: String, inviteId: String, token: String): String {
        require(businessIdPattern.matches(scope) && businessIdPattern.matches(inviteId) && businessKeyPattern.matches(token))
        return "$origin#business-invite/$scope/$inviteId/$token"
    }

    private fun gated(path: String): Request.Builder = Request.Builder()
        .url(checkNotNull(root.resolve(path))).cacheControl(uncached).apply {
            if (gatePassword.isNotEmpty()) header("Authorization", "Basic " + "zigs:$gatePassword".encodeToByteArray().base64())
        }

    private suspend fun response(request: Request, limit: Int = responseLimit): JSONObject = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(BusinessServiceError("offline", 503,
                    "The Business service did not answer. Check the connection and try again."))
            }

            override fun onResponse(call: Call, response: Response) {
                runCatching { response.use { readResponse(it, limit) } }.fold(continuation::resume, continuation::resumeWithException)
            }
        })
    }

    private fun readResponse(response: Response, limit: Int): JSONObject {
        val raw = response.body?.byteStream()?.readNBytes(limit + 1)
        val body = if (raw != null && raw.size <= limit) {
            runCatching { JSONObject(raw.decodeToString(throwOnInvalidSequence = true)) }.getOrNull()
        } else null
        if (response.isSuccessful && body != null) return body
        val error = body?.optJSONObject("error")
        val fallback = when (response.code) {
            401 -> "The Business service could not verify access."
            403 -> "Ask a Business admin for access."
            404 -> "This Business service is unavailable."
            else -> "The Business service could not complete this request."
        }
        throw BusinessServiceError(error?.text("code") ?: "service_unavailable",
            if (response.isSuccessful) 502 else response.code,
            error?.text("message")?.takeIf { it.length in 1..300 } ?: fallback)
    }

    private companion object {
        const val responseLimit = 1_048_576
        val json = "application/json".toMediaType()
        val uncached = CacheControl.Builder().noCache().noStore().build()
        fun jsonText(value: String): String = value.replace("\\/", "/")
    }
}

internal class BusinessInvitation(val origin: String?, val business: String, val id: String, val token: String) {
    companion object {
        private val link = Regex("(https://[^#\\s]+)?#business-invite/([a-f0-9]{32})/([a-f0-9]{32})/([a-f0-9]{64})")

        fun parse(text: String): BusinessInvitation {
            val match = link.matchEntire(text.trim()) ?: throw WalletFlowError("Paste one complete Business invitation.")
            val (address, business, id, token) = match.destructured
            val origin = address.takeIf(String::isNotEmpty)?.let {
                endpoint(it).newBuilder().encodedPath("/").build().toString()
            }
            return BusinessInvitation(origin, business, id, token)
        }
    }
}
