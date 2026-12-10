package app.zigs.android

import android.content.ContentResolver
import android.net.Uri
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.json.JSONArray
import org.json.JSONObject

internal val accountingFields = listOf("walletId", "batchId", "itemId", "status", "asset", "amountAtomic",
    "zigsFeeAtomic", "networkFeeAtomic", "providerFeeAtomic", "category", "reference", "settlementId", "reversalOf", "settledAt")

private val itemReference = Regex("[0-9]{1,3}")
private val accountingAtomic = Regex("0|[1-9][0-9]{0,38}")
private const val maximumExportRows = 5000

internal data class BusinessExportScope(val walletId: String, val fromDate: LocalDate, val toDate: LocalDate, val batchId: String?) {
    init {
        require(walletIdPattern.matches(walletId) && fromDate <= toDate && (batchId == null || businessIdPattern.matches(batchId))) {
            "Choose a valid wallet and date range."
        }
    }

    fun encode(): JSONObject = doc("walletIds" to JSONArray(listOf(walletId)), "batchId" to batchId,
        "from" to fromDate.utcMillis(), "to" to toDate.plusDays(1).utcMillis() - 1)
}

internal fun LocalDate.utcMillis(): Long = atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
internal fun utcDate(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atOffset(ZoneOffset.UTC).toLocalDate()

internal fun writeBusinessAccountingCsv(resolver: ContentResolver, uri: Uri, csv: String) {
    try {
        val output = resolver.openOutputStream(uri, "wt") ?: throw IOException()
        output.bufferedWriter(Charsets.UTF_8).use { it.write(csv) }
    } catch (_: IOException) {
        throw WalletFlowError("The accounting CSV could not be saved.")
    } catch (_: SecurityException) {
        throw WalletFlowError("Choose a location Android can write to.")
    }
}

internal data class BusinessExportPreview(
    val scope: BusinessExportScope, val rows: Int, val fingerprint: String, val expiresAt: Long,
) {
    fun current(now: Long = nowMillis()) = expiresAt > now

    fun encode(): JSONObject = doc("scope" to scope.encode(), "rowCount" to rows, "fields" to JSONArray(accountingFields),
        "fingerprint" to fingerprint, "expiresAt" to expiresAt)

    companion object {
        fun read(data: JSONObject, expected: BusinessExportScope): BusinessExportPreview {
            val scope = data.getJSONObject("scope")
            val wanted = expected.encode()
            val wallets = scope.getJSONArray("walletIds")
            val rows = data.whole("rowCount")
            val fingerprint = data.text("fingerprint")
            val expiry = data.whole("expiresAt")
            require(wallets.length() == 1 && wallets.opt(0) == expected.walletId && scope.has("batchId") &&
                scope.text("batchId") == expected.batchId && scope.whole("from") == wanted.whole("from") &&
                scope.whole("to") == wanted.whole("to") && data.getJSONArray("fields").matchesAccountingFields() &&
                rows != null && rows in 0L..maximumExportRows.toLong() && fingerprint != null && businessKeyPattern.matches(fingerprint) &&
                expiry != null && expiry > nowMillis()) { "The accounting export review could not be verified." }
            return BusinessExportPreview(expected, rows.toInt(), fingerprint, expiry)
        }
    }
}

private fun JSONArray.matchesAccountingFields() =
    length() == accountingFields.size && accountingFields.indices.all { opt(it) == accountingFields[it] }

internal data class BusinessAccountingItem(val batch: String, val id: String, val status: String, val amount: String)
internal data class BusinessAccountingBatch(val id: String, val label: String, val kind: String, val items: List<BusinessAccountingItem>)
internal data class BusinessAnnotation(val item: BusinessAccountingItem, val category: String, val reference: String, val revision: Long)

internal data class BusinessAccountingPage(
    val batches: List<BusinessAccountingBatch> = emptyList(),
    val batchCursor: String? = null,
    val preview: BusinessExportPreview? = null,
    val annotation: BusinessAnnotation? = null,
)

internal class BusinessAccounting(private val client: BusinessClient) {
    suspend fun batches(identity: BusinessIdentity, scope: BusinessSnapshot, wallet: String,
        previous: BusinessAccountingPage = BusinessAccountingPage()): BusinessAccountingPage {
        if (!scope.member.can(wallet, BusinessDuty.Payouts)) return BusinessAccountingPage()
        val data = records(identity, scope, wallet, "batches", previous.batchCursor)
        val rows = data.getJSONArray("records").documents().mapNotNull { row ->
            val id = row.text("id")?.takeIf(businessIdPattern::matches) ?: return@mapNotNull null
            val kind = row.text("kind") ?: return@mapNotNull null
            if (row.text("walletId") != wallet || (kind == "payroll" && !scope.member.can(wallet, BusinessDuty.Payroll))) {
                return@mapNotNull null
            }
            val items = row.getJSONArray("rows").documents().mapNotNull itemRow@{ item ->
                val itemId = item.text("id")?.takeIf(itemReference::matches) ?: return@itemRow null
                val asset = SwapAsset.entries.firstOrNull { it.symbol == item.text("asset") } ?: return@itemRow null
                val amount = item.text("amountAtomic")?.takeIf(accountingAtomic::matches) ?: return@itemRow null
                val status = item.text("status") ?: return@itemRow null
                BusinessAccountingItem(id, itemId, status, asset.format(amount))
            }
            BusinessAccountingBatch(id, row.text("label")?.take(160)?.takeIf(String::isNotBlank) ?: "Payment batch", kind, items)
        }
        return previous.copy(batches = (previous.batches + rows).distinctBy { it.id }, batchCursor = data.text("cursor"))
    }

    suspend fun preview(identity: BusinessIdentity, businessId: String, scope: BusinessExportScope): BusinessExportPreview {
        val fields = scope.encode().put("type", "export.preview")
        val response = client.command(identity, businessId, fields)
        return BusinessExportPreview.read(response.getJSONObject("preview"), scope)
    }

    suspend fun download(identity: BusinessIdentity, businessId: String, preview: BusinessExportPreview): String {
        require(preview.rows > 0 && preview.current()) { "Preview the current records before saving a CSV." }
        val response = client.command(identity, businessId, doc("type" to "export.download", "preview" to preview.encode()))
        val csv = response.text("csv")
        require(csv != null && response.whole("rowCount") == preview.rows.toLong() &&
            response.getJSONArray("fields").matchesAccountingFields()) { "The CSV does not match the reviewed export." }
        verifyBusinessCsv(csv, preview)
        return csv
    }

    suspend fun annotation(identity: BusinessIdentity, scope: BusinessSnapshot, wallet: String,
        item: BusinessAccountingItem): BusinessAnnotation {
        val prefix = "annotation:$wallet:${item.batch}:"
        var cursor: String? = prefix
        while (cursor != null) {
            val data = records(identity, scope, wallet, "annotations", cursor)
            val row = data.getJSONArray("records").documents().firstOrNull {
                it.text("walletId") == wallet && it.text("batchId") == item.batch && it.text("itemId") == item.id
            }
            if (row != null) return readAnnotation(row, wallet, item)
            cursor = data.text("cursor")?.takeIf { it.startsWith(prefix) && it > cursor.orEmpty() }
        }
        return BusinessAnnotation(item, "", "", 0)
    }

    suspend fun annotate(identity: BusinessIdentity, scope: BusinessSnapshot, wallet: String,
        current: BusinessAnnotation, category: String, reference: String): BusinessAnnotation {
        require(category.length <= 80 && reference.length <= 160) { "Shorten the category or payment reference." }
        val response = client.command(identity, scope.id, doc("type" to "accounting.annotate", "walletId" to wallet,
            "batchId" to current.item.batch, "itemId" to current.item.id, "expectedRevision" to current.revision,
            "category" to category, "reference" to reference))
        val annotation = readAnnotation(response.getJSONObject("annotation"), wallet, current.item)
        require(annotation.revision == current.revision + 1 && response.opt("chainFactsChanged") == false) {
            "The annotation update could not be verified."
        }
        return annotation
    }

    private fun readAnnotation(row: JSONObject, wallet: String, item: BusinessAccountingItem): BusinessAnnotation {
        val revision = row.whole("revision")
        require(row.text("walletId") == wallet && row.text("batchId") == item.batch && row.text("itemId") == item.id &&
            revision != null && revision > 0) { "The annotation does not match this wallet item." }
        return BusinessAnnotation(item, row.text("category").orEmpty().take(80), row.text("reference").orEmpty().take(160), revision)
    }

    private suspend fun records(identity: BusinessIdentity, scope: BusinessSnapshot, wallet: String,
        collection: String, cursor: String?): JSONObject {
        val command = doc("type" to "operations.snapshot", "walletId" to wallet, "collection" to collection)
        cursor?.let { command.put("cursor", it) }
        return client.command(identity, scope.id, command)
    }
}

private fun invalidCsv(): Nothing = throw WalletFlowError("The CSV does not match the reviewed export.")

private fun verifyBusinessCsv(csv: String, preview: BusinessExportPreview) {
    val header = accountingFields.joinToString(",") + "\r\n"
    if (!csv.startsWith(header)) invalidCsv()
    var offset = header.length
    repeat(preview.rows) { row ->
        accountingFields.forEachIndexed { column, _ ->
            if (csv.getOrNull(offset++) != '"') invalidCsv()
            val start = offset
            while (true) {
                val quote = csv.indexOf('"', offset)
                if (quote < 0) invalidCsv()
                offset = quote + 1
                if (csv.getOrNull(offset) != '"') {
                    if (column == 0 && csv.substring(start, quote) != preview.scope.walletId) invalidCsv()
                    val batch = preview.scope.batchId
                    if (column == 1 && batch != null && csv.substring(start, quote) != batch) invalidCsv()
                    break
                }
                offset++
            }
            if (column < accountingFields.lastIndex && csv.getOrNull(offset++) != ',') invalidCsv()
        }
        if (row < preview.rows - 1) {
            if (!csv.startsWith("\r\n", offset)) invalidCsv()
            offset += 2
        }
    }
    if (offset != csv.length) invalidCsv()
}
