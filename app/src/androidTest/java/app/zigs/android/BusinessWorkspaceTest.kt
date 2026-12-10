package app.zigs.android

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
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
class BusinessWorkspaceTest {
    private val worker = "http://127.0.0.1:18791/".toHttpUrl()
    private val fixture = "http://127.0.0.1:18792/"
    private val firstWallet = "1".repeat(20)
    private val client = OkHttpClient()

    @Test
    fun individualSetupReservesOneWalletAndReusesTheOriginalPrivateInvoice() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticBusiness") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-individual-setup-fixture-" + randomBytes(8).hex()
        val vault = WalletVault(context, alias)
        val library = WalletLibrary(vault)
        val service = BusinessClient(client, worker)
        val actor = library.messagingPlanIdentity()
        val scope = "0".repeat(32)
        try {
            control("individual-campaign", doc("scope" to scope, "exhausted" to false))
            assertEquals("0", WalletSetupOffer.read(service.campaign()).price)
            val free = individualSetupFixture("0", addPro = false)
            val freeId = free.getString("group")
            val freeDraft = checkNotNull(free.individualSetup())
            library.save(free)
            control("drop-individual-reserve", doc("scope" to scope, "walletId" to freeId))
            val freePlan = IndividualWalletPlan(service, actor, freeId)
            val lost = runCatching { freePlan.reserve(freeDraft) }.exceptionOrNull() as BusinessServiceError
            assertEquals(503, lost.status)
            val reserved = freePlan.reserve(checkNotNull(library.record(freeId)?.individualSetup()))
            assertEquals(IndividualClaim.Reserved, reserved.claim)
            assertEquals(freeDraft.id, reserved.id)
            assertTrue(runCatching { freePlan.confirm(reserved) }.isFailure)
            publishIndividualRoot(free)
            assertEquals(IndividualClaim.Confirmed, freePlan.confirm(reserved).claim)

            control("individual-campaign", doc("scope" to scope, "exhausted" to true))
            assertEquals(individualWalletPrice, WalletSetupOffer.read(service.campaign()).price)
            val paid = individualSetupFixture(individualWalletPrice, addPro = true)
            val paidId = paid.getString("group")
            val paidPlan = IndividualWalletPlan(service, actor, paidId)
            val draft = checkNotNull(paid.individualSetup())
            val changed = runCatching { paidPlan.reserve(draft.copy(price = "0")) }.exceptionOrNull() as BusinessServiceError
            assertEquals("price_changed", changed.code)
            val pending = paidPlan.reserve(draft)
            val terms = checkNotNull(paidPlan.invoice(pending)).terms
            assertEquals(IndividualClaim.PaymentPending, pending.claim)
            assertEquals(individualWalletPrice, terms.amount)
            assertEquals(draft.id, terms.creation)
            assertFalse(pending.claim.canOpen)
            assertTrue(runCatching { paidPlan.confirm(pending) }.isFailure)

            fun save(state: IndividualSetup) {
                paid.getJSONObject("local").put(individualCreationField, state.store())
                library.save(paid)
            }
            save(pending)
            val waiting = paidPlan.checkReceipt(pending, "synthetic-still-pending", ::save)
            assertEquals(BusinessReceiptStatus.Pending, paidPlan.invoice(waiting)?.receipt)
            val saved = checkNotNull(WalletLibrary(WalletVault(context, alias)).record(paidId)?.individualSetup())
            assertEquals(terms, paidPlan.invoice(paidPlan.reserve(saved))?.terms)
            val verified = paidPlan.checkReceipt(saved, "synthetic-first-finalized-" + randomBytes(8).hex(), ::save)
            assertEquals(IndividualClaim.PaymentConfirmed, verified.claim)
            assertTrue(verified.addPro)
            publishIndividualRoot(paid)
            val confirmed = paidPlan.confirm(verified)
            assertEquals(IndividualClaim.Confirmed, confirmed.claim)
            assertEquals(confirmed, paidPlan.confirm(confirmed))
            assertTrue(confirmed.addPro)
            val pro = WalletPro(service, library, paidId).request(null)
            assertEquals(walletProPrice, pro.invoice?.terms?.amount)
            assertFalse(checkNotNull(pro.status).active())
        } finally {
            control("individual-campaign", doc("scope" to scope, "exhausted" to false))
            vault.lock()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }

    private fun individualSetupFixture(price: String, addPro: Boolean): JSONObject {
        val secret = randomBytes(32).base64Url()
        val group = RelayAuth.namespace(RelayAuth.credential(secret))
        val rules = WalletRules(2, 2, WalletNetwork.Mainnet)
        val record = businessRecord(group, secret, "Example personal wallet", rules, 1)
        val draft = IndividualSetup(randomBytes(16).hex(), price, addPro)
        record.getJSONObject("local").put(individualCreationField, draft.store())
        return record
    }

    private suspend fun publishIndividualRoot(record: JSONObject) {
        val wallet = SharedWallet({}, record, client, worker)
        try {
            wallet.relay.awaitSnapshot()
            WalletSetup(wallet) { 3_000_000L }.advance(wallet.records())
            withTimeout(10_000) {
                while (wallet.records().root == null) delay(50)
            }
        } finally {
            wallet.relay.close()
        }
    }

    @Test
    fun individualProRecoversCheckoutAndSharesVerifiedStatusWithWeb() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticBusiness") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-pro-fixture-" + randomBytes(8).hex()
        val wallet = randomBytes(10).hex()
        val scope = doc("scope" to "0".repeat(32), "walletId" to wallet)
        val service = BusinessClient(client, worker)
        val vault = WalletVault(context, alias)
        val library = WalletLibrary(vault)
        val tools = WalletToolPlans(library, client)
        fun saveFixtureWallet(id: String, origin: String) = library.save(doc("group" to id,
            "walletName" to "Example wallet", "relayUrl" to origin, "local" to doc("keyPackage" to "synthetic-signing-share")))
        try {
            control("seed-wallet-pro", scope)
            saveFixtureWallet(wallet, service.origin)
            val checkout = WalletPro(service, library, wallet)
            val initial = checkNotNull(checkout.open().status)
            assertFalse(initial.active())
            assertTrue(initial.billingReady)
            assertEquals(ProToolAccess.ProRequired, tools.wallet(worker, "", wallet).access())
            assertEquals(ProToolAccess.ProRequired, tools.device(worker, "").access())
            val lost = runCatching { checkout.request(null) }.exceptionOrNull() as BusinessServiceError
            assertEquals(503, lost.status)
            val invoice = checkNotNull(checkout.request(null).invoice)
            assertEquals(wallet, invoice.terms.wallet)
            assertEquals("200000000", invoice.store().text("amountLamports"))
            assertEquals(invoice, WalletPro(service, library, wallet).open().invoice)
            runCatching { WalletPlanInvoice.read(invoice.store().put("receiver", "solana-mainnet:" + "ff".repeat(99)),
                wallet, library.messagingPlanIdentity().publicKey) }.onSuccess { error("Destination change accepted") }
            val pending = checkout.check(invoice.terms.id, "synthetic-still-pending")
            assertEquals(BusinessReceiptStatus.Pending, pending.receipt)
            val reopened = WalletPro(service, library, wallet)
            assertFalse(checkNotNull(reopened.open().invoice).canPay(initial.now()))
            assertFalse(WalletProStatus.read(control("web-wallet-pro", scope)).active())
            val verified = reopened.check(invoice.terms.id, "synthetic-first-finalized-" + randomBytes(8).hex())
            assertTrue(verified.paid)
            assertEquals(invoice.terms, verified.terms)
            val web = WalletProStatus.read(control("web-wallet-pro", scope))
            assertTrue(web.active())
            assertEquals(web.period, reopened.refresh().period)
            val stopped = checkNotNull(reopened.stop().period)
            assertEquals(web.period?.end, stopped.end)
            assertFalse(stopped.renews)
            assertEquals(stopped, WalletProStatus.read(control("web-wallet-pro", scope)).period)
            assertTrue(reopened.refresh().active())
            val other = randomBytes(10).hex()
            control("seed-wallet-pro", doc("scope" to "0".repeat(32), "walletId" to other))
            saveFixtureWallet(other, service.origin)
            assertEquals(ProToolAccess.Allowed, tools.wallet(worker, "", wallet).access())
            assertEquals(ProToolAccess.ProRequired, tools.wallet(worker, "", other).access())
            assertEquals(ProToolAccess.Allowed, tools.device(worker, "").access())
            saveFixtureWallet(wallet, "https://relay.example.invalid/")
            assertEquals(ProToolAccess.ProRequired, tools.device(worker, "").access())
        } finally {
            vault.lock()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }

    @Test
    fun verifiesSignedBusinessAccessWithTheWebWorker() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticBusiness") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-business-fixture-" + randomBytes(8).hex()
        val bridge = BusinessClient(client, worker)
        val library = WalletLibrary(WalletVault(context, alias))
        val admin = BusinessWorkspace(bridge, { library.businessProfile(bridge.origin) },
            { library.saveBusinessProfile(bridge.origin, it) })
        try {
            assertEquals(true, admin.open().available)
            val label = "Example / \"Treasury\" – 例"
            val created = admin.create(admin.open(), label)
            val scope = checkNotNull(created.snapshot)
            assertEquals(label, scope.label)
            assertEquals(BusinessRole.Admin, scope.member.role)
            assertFalse(scope.active())
            val stored = checkNotNull(library.businessProfile(bridge.origin))
            assertTrue(library.wallets().isEmpty())
            assertEquals(null, library.businessProfile("https://example.invalid/"))
            assertTrue(bridge.command(stored.identity, scope.id,
                doc("type" to "business.create", "label" to label)).has("member"))
            control("seed", doc("scope" to scope.id, "actor" to stored.identity.publicKey))

            val opened = admin.open()
            assertEquals(2, opened.treasury?.wallets?.size)
            val total = checkNotNull(opened.treasury).totals.single()
            assertEquals("8.300000001 SOL", total.asset.format(checkNotNull(total.amount)))
            assertTrue(opened.treasury.wallets.all { wallet ->
                wallet.balances.filter { it.asset == SwapAsset.Zec }.all { it.status == "stale" && it.amount == null }
            })
            assertEquals(setOf("payout", "payroll"), opened.treasury.wallets.first { it.wallet.id == firstWallet }
                .pending.map { it.kind.wire }.toSet())

            val (team, invite) = admin.saveMember(opened, BusinessMemberDraft("Android bookkeeper", BusinessRole.Bookkeeper,
                mapOf(firstWallet to setOf(BusinessDuty.Treasury, BusinessDuty.Payouts, BusinessDuty.Export))))
            val acceptedLink = checkNotNull(invite)
            var readerProfile: BusinessProfile? = null
            val reader = BusinessWorkspace(bridge, { readerProfile }, { readerProfile = it })
            val fragment = acceptedLink.substring(acceptedLink.indexOf('#'))
            assertFalse(bridge.accepts(BusinessInvitation.parse("https://example.invalid/" + fragment)))
            val memberArea = reader.accept(reader.open(), BusinessInvitation.parse(fragment))
            val membership = checkNotNull(memberArea.snapshot)
            assertEquals("Android bookkeeper", membership.member.label)
            assertEquals(listOf(firstWallet), membership.wallets.map { it.id })
            assertEquals("1250000001", memberArea.treasury?.totals?.single()?.amount)
            assertEquals("payout", memberArea.treasury?.wallets?.single()?.pending?.single()?.kind?.wire)
            val records = reader.select(memberArea, scope.id, BusinessSection.Payouts)
            assertEquals("Synthetic supplies", records.batches?.entries?.single()?.label)
            assertEquals(null, reader.select(memberArea, scope.id, BusinessSection.Payroll).batches)
            assertEquals(null, reader.select(memberArea, scope.id, BusinessSection.Team).team)
            assertEquals(null, reader.select(memberArea, scope.id, BusinessSection.Billing).billing)
            val request = BusinessSupportRequest(randomBytes(16).hex(), "Synthetic support request", firstWallet)
            assertEquals(request.id, reader.sendSupport(memberArea, request).supportReference)
            assertEquals(request.id, reader.sendSupport(memberArea, request).supportReference)
            assertEquals(null, reader.sendSupport(memberArea,
                BusinessSupportRequest(randomBytes(16).hex(), "Unassigned wallet", "2".repeat(20))).supportReference)

            val (withWeb, webInvite) = admin.saveMember(team, BusinessMemberDraft("Web teammate", BusinessRole.Member,
                mapOf(firstWallet to setOf(BusinessDuty.Treasury))))
            val webMember = control("accept", doc("scope" to scope.id, "invite" to checkNotNull(webInvite))).getJSONObject("member")
            assertEquals("Web teammate", webMember.getString("label"))
            assertEquals(scope.id, control("snapshot", doc("scope" to scope.id)).getJSONObject("business").getString("id"))

            val (edited, _) = admin.saveMember(withWeb, BusinessMemberDraft(membership.member.label, BusinessRole.Bookkeeper,
                mapOf(firstWallet to setOf(BusinessDuty.Treasury)), membership.member))
            assertEquals(null, reader.select(records, scope.id, BusinessSection.Payouts).batches)
            val latest = checkNotNull(edited.team).members.first { it.id == membership.member.id }
            val revoked = admin.revokeMember(edited, latest)
            assertTrue(reader.open().unavailable)
            assertTrue(runCatching { reader.select(memberArea, scope.id, BusinessSection.Treasury) }
                .exceptionOrNull() is BusinessServiceError)

            val webAccess = checkNotNull(revoked.team).members.first { it.id == webMember.getString("id") }
            val afterWebRevoke = admin.revokeMember(revoked, webAccess)
            assertEquals("revoked", afterWebRevoke.team?.members?.first { it.id == webAccess.id }?.status)
            control("snapshot", doc("scope" to scope.id), expected = 403)

            val passphrase = "synthetic business recovery phrase"
            val backup = admin.backup(passphrase)
            val openedBackup = RecoveryFile.open(backup.content, passphrase)
            val restored = BusinessProfile.restore(openedBackup, null)
            assertEquals(stored.identity.publicKey, restored.identity.publicKey)
            assertEquals(listOf(scope.id), restored.businesses)
            assertTrue(runCatching { BusinessProfile.restore(openedBackup, readerProfile) }.isFailure)
            assertEquals(true, admin.cancelRenewal(afterWebRevoke).snapshot?.cancelAtPeriodEnd)
        } finally {
            File(context.noBackupFilesDir, "$alias.sealed").delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        }
    }

    @Test
    fun businessProActivatesOnlyAfterTheWorkerVerifiesThePrivateReceipt() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticBusiness") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-business-billing-fixture-" + randomBytes(8).hex()
        val run = randomBytes(8).hex()
        val firstReceipt = "synthetic-first-finalized-$run"
        val service = BusinessClient(client, worker)
        fun controller(): BusinessWorkspace {
            val library = WalletLibrary(WalletVault(context, alias))
            return BusinessWorkspace(service, { library.businessProfile(service.origin) },
                { library.saveBusinessProfile(service.origin, it) })
        }
        try {
            val admin = controller()
            val first = billing(admin, "Example Pro business")
            val second = billing(admin, "Example second business")
            val firstId = checkNotNull(first.snapshot).id
            val secondId = checkNotNull(second.snapshot).id
            assertTrue(first.snapshot.billingReady)
            assertFalse(first.snapshot.active())
            val (_, webInvite) = admin.saveMember(first, BusinessMemberDraft("Example web admin", BusinessRole.Admin))
            val webAdmin = control("accept", doc("scope" to firstId, "invite" to checkNotNull(webInvite))).getJSONObject("member")
            val browserInvoice = control("issue-invoice", doc("scope" to firstId)).getJSONObject("invoice")
            val invoice = checkNotNull(admin.requestInvoice(first).billing?.invoice)
            assertEquals(browserInvoice.getString("id"), invoice.id)
            assertEquals(webAdmin.getString("id"), invoice.terms.actor)
            val retry = admin.requestInvoice(first)
            assertEquals(invoice.id, retry.billing?.invoice?.id)
            assertEquals(BusinessBillingNetwork.Mainnet, invoice.terms.network)
            assertTrue(invoice.canPay())
            assertEquals(firstId, invoice.terms.scope)
            val other = admin.requestInvoice(second)
            val otherInvoice = checkNotNull(other.billing?.invoice)

            val wrongAmount = invoice.store().put("amountLamports", "2")
            val wrongNetwork = invoice.store().put("network", "devnet")
            val wrongReceiver = invoice.store().put("receiver", "solana-mainnet:" + "ff".repeat(99))
            for (row in listOf(wrongAmount, wrongNetwork, wrongReceiver)) {
                assertThrows(BusinessServiceError::class.java) { BusinessInvoice.read(row, firstId) }
            }
            assertThrows(BusinessServiceError::class.java) { BusinessInvoice.read(invoice.store(), secondId) }

            val waiting = admin.checkInvoice(retry, invoice.id, "synthetic-still-pending")
            assertEquals(BusinessReceiptStatus.Pending, waiting.billing?.receipt)
            assertFalse(checkNotNull(waiting.snapshot).active())
            assertFalse(checkNotNull(waiting.billing?.invoice).canPay())
            val reopened = controller()
            val current = reopened.select(reopened.open(), firstId, BusinessSection.Billing)
            assertEquals(invoice.id, current.billing?.invoice?.id)
            assertFalse(checkNotNull(current.billing?.invoice).canPay())
            val rejected = reopened.checkInvoice(current, invoice.id, "synthetic-unverified")
            assertEquals(BusinessReceiptStatus.Unverified, rejected.billing?.receipt)
            assertFalse(checkNotNull(rejected.snapshot).active())
            val settled = reopened.checkInvoice(rejected, invoice.id, firstReceipt)
            assertEquals(BusinessReceiptStatus.Paid, settled.billing?.receipt)
            val periodEnd = checkNotNull(settled.snapshot).periodEnd
            assertTrue(settled.snapshot.active())
            val paid = reopened.openInvoice(settled, invoice.id)
            assertEquals(BusinessInvoiceStatus.Paid, paid.billing?.invoice?.status)
            assertEquals(periodEnd, paid.snapshot?.periodEnd)

            val replay = reopened.checkInvoice(other, otherInvoice.id, firstReceipt)
            assertEquals(BusinessReceiptStatus.Unverified, replay.billing?.receipt)
            assertFalse(checkNotNull(replay.snapshot).active())
            val independentlyPaid = reopened.checkInvoice(replay, otherInvoice.id, "synthetic-renewal-finalized-$run")
            assertTrue(checkNotNull(independentlyPaid.snapshot).active())

            val expiredBusiness = billing(reopened, "Example expired invoice")
            val expiredScope = checkNotNull(expiredBusiness.snapshot).id
            val profile = checkNotNull(WalletLibrary(WalletVault(context, alias)).businessProfile(service.origin))
            val raw = service.command(profile.identity, expiredScope, doc("type" to "billing.invoice")).getJSONObject("invoice")
            val expiredId = raw.getString("id")
            control("expire", doc("scope" to expiredScope, "invoiceId" to expiredId))
            val expired = reopened.openInvoice(expiredBusiness, expiredId)
            assertTrue(checkNotNull(expired.billing?.invoice).expired())
            val replacement = reopened.requestInvoice(expired, expiredId)
            assertFalse(expiredId == replacement.billing?.invoice?.id)
            assertTrue(checkNotNull(replacement.billing).history.any { it.id == expiredId })
            val old = reopened.openInvoice(replacement, expiredId)
            val late = reopened.checkInvoice(old, expiredId, "synthetic-expired-finalized-$run")
            assertEquals(BusinessInvoiceStatus.Paid, late.billing?.invoice?.status)
            assertTrue(checkNotNull(late.snapshot).active())

            val cancelled = reopened.cancelRenewal(paid)
            assertTrue(checkNotNull(cancelled.snapshot).cancelAtPeriodEnd)
            assertEquals(periodEnd, cancelled.snapshot.periodEnd)
        } finally {
            File(context.noBackupFilesDir, "$alias.sealed").delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        }
    }

    private suspend fun billing(admin: BusinessWorkspace, name: String): BusinessPage {
        val page = admin.create(admin.open(), name)
        return admin.select(page, checkNotNull(page.snapshot).id, BusinessSection.Billing)
    }

    @Test
    fun createsOneBusinessWalletAcrossAnInterruptedAttachmentAndFinishesTwoDeviceSetup() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticBusiness") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-business-wallet-fixture-" + randomBytes(8).hex()
        val library = WalletLibrary(WalletVault(context, alias))
        val service = BusinessClient(client, worker)
        val workspace = BusinessWorkspace(service, { library.businessProfile(service.origin) },
            { library.saveBusinessProfile(service.origin, it) })
        val rules = WalletRules(2, 2, WalletNetwork.Mainnet)
        val secret = randomBytes(32).base64Url()
        val group = RelayAuth.namespace(RelayAuth.credential(secret))
        val label = "Example Business operating wallet"
        try {
            val created = checkNotNull(workspace.create(workspace.open(), "Example Business wallet workspace").snapshot)
            assertTrue(runCatching { workspace.newWalletPlan(created.id) }.isFailure)
            val actor = checkNotNull(library.businessProfile(service.origin)).identity
            val inactive = BusinessWalletCreation(created.id, actor.publicKey, randomBytes(16).hex(), service.origin)
            val attempt = businessRecord(group, secret, label, rules, 1, inactive)
            library.save(attempt)
            val first = SharedWallet(library::save, attempt, client, worker)
            try {
                val denied = runCatching {
                    BusinessWalletSetup(service, actor).finish(first, WalletSetup(first) { 3_000_000L }, inactive)
                }.exceptionOrNull() as BusinessServiceError
                assertEquals("subscription_inactive", denied.code)
                assertEquals(null, first.records().root)
            } finally {
                first.relay.close()
            }

            control("activate", doc("scope" to created.id, "actor" to actor.publicKey))
            val plan = workspace.newWalletPlan(created.id)
            val original = checkNotNull(library.record(group))
            original.getJSONObject("local").put(businessWalletSetupField, plan.encode())
            library.save(original)
            control("drop-next-attach", doc("scope" to created.id, "walletId" to group))

            val creator = SharedWallet(library::save, original, client, worker)
            try {
                val failed = runCatching {
                    BusinessWalletSetup(service, actor).finish(creator, WalletSetup(creator) { 3_000_000L }, plan)
                }.exceptionOrNull() as BusinessServiceError
                assertEquals(503, failed.status)
                assertEquals(label, creator.records().root?.text("name"))
                assertEquals(false, library.wallets().single().businessCreation?.attached)
            } finally {
                creator.relay.close()
            }

            val reopened = WalletLibrary(WalletVault(context, alias))
            val saved = checkNotNull(reopened.record(group))
            val device = SharedWallet(reopened::save, saved, client, worker)
            val other = SharedWallet({}, businessRecord(group, secret, label, rules, 0), client, worker)
            try {
                assertEquals(plan, device.businessWalletCreation)
                val ceremony = WalletSetup(device) { 3_000_000L }
                BusinessWalletSetup(service, actor).finish(device, ceremony, plan)
                assertTrue(checkNotNull(reopened.wallets().single().businessCreation).attached)
                val updated = checkNotNull(workspace.select(workspace.open(), created.id, BusinessSection.Overview).snapshot)
                assertEquals(1L, updated.walletCount)
                assertEquals(listOf(BusinessWallet(group, label)), updated.wallets)
                assertEquals(actor.publicKey, updated.member.id)
                assertEquals(1, device.index)
                assertEquals(null, other.businessWalletCreation)
                other.relay.awaitSnapshot()
                verifyTwoDeviceWallet(device, ceremony, other, WalletSetup(other) { 3_000_000L })
            } finally {
                device.relay.close()
                other.relay.close()
            }
        } finally {
            File(context.noBackupFilesDir, "$alias.sealed").delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        }
    }

    @Test
    fun convertsAnExistingWalletWithAndroidAndWebSignerApprovals() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticBusiness") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-conversion-fixture-" + randomBytes(8).hex()
        val library = WalletLibrary(WalletVault(context, alias))
        val service = BusinessClient(client, worker)
        val workspace = BusinessWorkspace(service, { library.businessProfile(service.origin) },
            { library.saveBusinessProfile(service.origin, it) })
        val rules = WalletRules(2, 2, WalletNetwork.Mainnet)
        val secret = randomBytes(32).base64Url()
        val group = RelayAuth.namespace(RelayAuth.credential(secret))
        val label = "Example existing wallet"
        val scope = checkNotNull(workspace.create(workspace.open(), "Example conversion Business").snapshot)
        val profile = checkNotNull(library.businessProfile(service.origin))
        val webSigner = control("conversion-peer", doc("scope" to scope.id))
        val creator = businessRecord(group, secret, label, rules, 1)
        val joining = businessRecord(group, secret, label, rules, 0)
        joining.getJSONObject("local").put("signPk", webSigner.getString("signPk")).put("signSk", webSigner.getString("signSk"))
        library.save(creator)
        val first = SharedWallet(library::save, creator, client, worker)
        val second = SharedWallet({}, joining, client, worker)
        try {
            val firstSetup = WalletSetup(first) { 3_000_000L }
            val secondSetup = WalletSetup(second) { 3_000_000L }
            first.relay.awaitSnapshot()
            second.relay.awaitSnapshot()
            verifyTwoDeviceWallet(first, firstSetup, second, secondSetup)
            val initialAddress = firstSetup.advance(first.records()).wallet?.text("address")
            val makerKey = first.local.get("keyPackage").toString()
            val next = BusinessConversion(first, service, profile)
            assertTrue(runCatching { next.start(scope.id) }.isFailure)
            control("activate", doc("scope" to scope.id, "actor" to profile.identity.publicKey))
            control("enrol-conversion", doc("scope" to scope.id, "walletId" to group, "firstSeat" to first.local.text("signPk")))
            next.start(scope.id)
            val reviewed = withTimeout(6000) {
                var result = next.open().reviews.singleOrNull()
                while (result == null || result.approvedSeats(nowMillis()).isEmpty()) {
                    delay(120)
                    result = next.open().reviews.singleOrNull()
                }
                result
            }
            val request = reviewed.request
            val binding = request.binding
            assertEquals(setOf(1), reviewed.approvedSeats(nowMillis()))
            assertEquals(scope.id, binding.businessId)
            assertTrue(runCatching { next.complete(request) }.isFailure)
            val recorded = checkNotNull(first.records().read("plan-approvals/${binding.operationId}-1", 1))
            val single = doc("path" to "${binding.operationId}-1", "document" to recorded)
            val rejected = runCatching { service.command(profile.identity, scope.id,
                doc("type" to "wallet.attach", "walletId" to group, "operationId" to binding.operationId, "label" to label,
                    "proof" to doc("binding" to binding.encode(), "approvals" to JSONArray(listOf(single, single))))) }
                .exceptionOrNull() as BusinessServiceError
            assertEquals("quorum_required", rejected.code)

            val signer = BusinessConversion(second, service, null)
            assertTrue(runCatching { signer.approve(request.copy(binding = binding.copy(businessId = "e".repeat(32)))) }.isFailure)
            assertTrue(runCatching { signer.complete(request) }.isFailure)
            signer.approve(request)
            awaitConversionApproval(next, 2)

            for (variant in listOf("different-business", "expired")) {
                control("browser-approval", doc("scope" to scope.id, "walletId" to group, "operationId" to binding.operationId,
                    "secret" to secret, "variant" to variant))
                awaitConversionApproval(next, 1)
                assertTrue(runCatching { next.complete(request) }.isFailure)
            }
            control("browser-approval", doc("scope" to scope.id, "walletId" to group, "operationId" to binding.operationId,
                "secret" to secret, "variant" to "valid"))
            awaitConversionApproval(next, 2)
            control("drop-next-attach", doc("scope" to scope.id, "walletId" to group))
            val lost = runCatching { next.complete(request) }.exceptionOrNull() as BusinessServiceError
            assertEquals(503, lost.status)
            assertEquals(null, next.open().assignment)
            val reopened = SharedWallet(library::save, checkNotNull(library.record(group)), client, worker)
            try {
                val recovered = BusinessConversion(reopened, service, profile).complete(request)
                assertEquals(binding, recovered.assignment)
                assertEquals(null, recovered.draft)
                assertEquals(group, recovered.workspaces.single().wallets.single().id)
                assertEquals(1L, recovered.workspaces.single().walletCount)
                assertEquals(rules, reopened.rules)
                assertTrue(reopened.local.get("keyPackage").toString() == makerKey)
                val address = WalletSetup(reopened) { 3_000_000L }.advance(reopened.records()).wallet?.text("address")
                assertEquals(initialAddress, address)
            } finally {
                reopened.relay.close()
            }
        } finally {
            first.relay.close()
            second.relay.close()
            File(context.noBackupFilesDir, "$alias.sealed").delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        }
    }

    private suspend fun awaitConversionApproval(flow: BusinessConversion, count: Int) {
        withTimeout(7000) {
            while (flow.open().reviews.single().approvedSeats(nowMillis()).size != count) delay(100)
        }
    }

    @Test
    fun reviewsAuthorizedAccountingRowsAndSavesTheWorkerCsv() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticBusiness") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-accounting-fixture-" + randomBytes(8).hex()
        val service = BusinessClient(client, worker)
        val library = WalletLibrary(WalletVault(context, alias))
        val admin = BusinessWorkspace(service, { library.businessProfile(service.origin) },
            { library.saveBusinessProfile(service.origin, it) })
        val file = File.createTempFile("synthetic-accounting-", ".csv", context.cacheDir)
        try {
            val created = admin.create(admin.open(), "Example accounting Business")
            val scope = checkNotNull(created.snapshot)
            control("seed-accounting", doc("scope" to scope.id, "actor" to scope.member.id))
            val section = admin.select(created, scope.id, BusinessSection.Accounting, firstWallet)
            val adminBatches = checkNotNull(section.accounting).batches
            assertTrue(adminBatches.any { it.kind == "payroll" })
            assertTrue(adminBatches.any { it.kind == "template" })
            val batchId = "5".repeat(32)
            val batch = adminBatches.first { it.id == batchId }
            val row = batch.items.first { it.id == "1" }
            assertEquals("0.500000001 SOL", row.amount)
            val day = LocalDate.of(2026, 2, 1)
            val all = BusinessExportScope(firstWallet, day, day, null)
            val one = all.copy(batchId = batchId)
            val adminPreview = admin.previewExport(section, all)
            assertEquals(4, adminPreview.accounting?.preview?.rows)
            val selected = admin.previewExport(section, one)
            val selectedReview = checkNotNull(selected.accounting?.preview)
            assertEquals(3, selectedReview.rows)
            assertEquals(86_399_999L, one.encode().getLong("to") - one.encode().getLong("from"))

            val (_, invitation) = admin.saveMember(section, BusinessMemberDraft("Example accounting reviewer",
                BusinessRole.Bookkeeper, mapOf(firstWallet to setOf(BusinessDuty.Export, BusinessDuty.Accounting, BusinessDuty.Payouts))))
            var readerProfile: BusinessProfile? = null
            val reader = BusinessWorkspace(service, { readerProfile }, { readerProfile = it })
            val fragment = checkNotNull(invitation).substringAfter('#')
            val accepted = reader.accept(reader.open(), BusinessInvitation.parse("#$fragment"))
            val memberId = checkNotNull(accepted.snapshot).member.id
            val accounting = reader.select(accepted, scope.id, BusinessSection.Accounting, firstWallet)
            assertTrue(checkNotNull(accounting.accounting).batches.none { it.kind == "payroll" })
            val filtered = reader.previewExport(accounting, all)
            assertEquals(3, filtered.accounting?.preview?.rows)

            val original = reader.openAnnotation(accounting, row)
            val revisionZero = checkNotNull(original.accounting?.annotation)
            assertEquals(0L, revisionZero.revision)
            val adminOpened = admin.openAnnotation(section, row)
            val adminEdit = checkNotNull(adminOpened.accounting?.annotation)
            val note = "Example \"reference\"\nSecond line"
            val saved = admin.saveAnnotation(adminOpened, adminEdit, "=2+2", note)
            assertEquals(1L, saved.accounting?.annotation?.revision)
            val conflict = runCatching { reader.saveAnnotation(original, revisionZero, "Outdated category", "") }
                .exceptionOrNull() as BusinessServiceError
            assertEquals("annotation_changed", conflict.code)
            val stale = runCatching { admin.downloadExport(selected, selectedReview) }.exceptionOrNull() as BusinessServiceError
            assertEquals("review_expired", stale.code)

            val latest = reader.openAnnotation(accounting, row)
            assertEquals(note, latest.accounting?.annotation?.reference)
            val reviewed = reader.previewExport(latest, one)
            val verified = checkNotNull(reviewed.accounting?.preview)
            val csv = reader.downloadExport(reviewed, verified)
            assertTrue(csv.startsWith(accountingFields.joinToString(",") + "\r\n"))
            assertTrue(csv.contains("\"'=2+2\""))
            assertTrue(csv.contains("\"Example \"\"reference\"\"\nSecond line\""))
            assertTrue(csv.contains("\"500000001\",\"17\",\"6800\",\"0\""))
            assertTrue(csv.contains("\"reversed\""))
            assertTrue(csv.contains("\"approval-pending\""))
            for (excluded in listOf("synthetic-private-payroll", "synthetic-next-day", "synthetic-prior-day",
                "synthetic-excluded-destination", "7".repeat(32), "8".repeat(32))) {
                assertFalse(csv.contains(excluded))
            }
            writeBusinessAccountingCsv(context.contentResolver, Uri.fromFile(file), csv)
            assertTrue(file.readBytes().contentEquals(csv.encodeToByteArray()))

            val empty = reader.previewExport(accounting, one.copy(fromDate = day.minusDays(2), toDate = day.minusDays(2)))
            assertEquals(0, empty.accounting?.preview?.rows)
            assertTrue(runCatching { reader.downloadExport(empty, checkNotNull(empty.accounting?.preview)) }.isFailure)

            val team = admin.select(created, scope.id, BusinessSection.Team)
            val readerRecord = checkNotNull(team.team).members.first { it.id == memberId }
            admin.saveMember(team, BusinessMemberDraft(readerRecord.label, readerRecord.role, emptyMap(), readerRecord))
            val revoked = runCatching { reader.downloadExport(reviewed, verified) }.exceptionOrNull() as BusinessServiceError
            assertEquals(403, revoked.status)
        } finally {
            file.delete()
            File(context.noBackupFilesDir, "$alias.sealed").delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        }
    }

    @Test
    fun independentlyApprovesTrustedRecipientChangesAndEnforcesWalletScope() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticBusiness") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-recipient-fixture-" + randomBytes(8).hex()
        val service = BusinessClient(client, worker)
        val library = WalletLibrary(WalletVault(context, alias))
        val secondWallet = "2".repeat(20)
        fun workspace(saved: WalletLibrary) = BusinessWorkspace(service, { saved.businessProfile(service.origin) },
            { saved.saveBusinessProfile(service.origin, it) })
        val admin = workspace(library)
        try {
            val created = admin.create(admin.open(), "Example recipient Business")
            val scope = checkNotNull(created.snapshot)
            val identity = checkNotNull(library.businessProfile(service.origin)).identity
            control("seed-recipients", doc("scope" to scope.id, "actor" to scope.member.id))
            val first = admin.select(created, scope.id, BusinessSection.Recipients, firstWallet)
            val destination = BusinessDestination("Supplier", BusinessPaymentRoute.ZecShielded,
                "u1" + "q".repeat(70), RecipientVisibility.Business)
            val wrongNetwork = destination.copy(route = BusinessPaymentRoute.SolPrivate, address = "solana-devnet:" + "ab".repeat(99))
            val rejectedNetwork = runCatching { admin.proposeRecipient(first, null, wrongNetwork) }.exceptionOrNull() as BusinessServiceError
            assertEquals("invalid_destination", rejectedNetwork.code)
            assertEquals(null, library.businessProfile(service.origin)?.recipientChange(scope.id, firstWallet))

            control("drop-next-recipient", doc("scope" to scope.id))
            val lost = runCatching { admin.proposeRecipient(first, null, destination) }.exceptionOrNull() as BusinessServiceError
            assertEquals(503, lost.status)
            val saved = checkNotNull(library.businessProfile(service.origin)?.recipientChange(scope.id, firstWallet))
            val reopened = workspace(WalletLibrary(WalletVault(context, alias)))
            val pendingArea = reopened.select(reopened.open(), scope.id, BusinessSection.Recipients, firstWallet)
            val pending = checkNotNull(pendingArea.recipientBook).entries.single()
            assertEquals(saved.id, pending.id)
            assertEquals(saved.operation, pending.pending?.operation)
            assertEquals(destination, pending.pending?.destination)
            assertEquals(null, pending.destination)
            assertFalse(pending.usable)
            assertEquals(null, library.businessProfile(service.origin)?.recipientChange(scope.id, firstWallet))
            assertTrue(runCatching { reopened.approveRecipient(pendingArea, pending) }.isFailure)
            val independent = runCatching { service.command(identity, scope.id, doc("type" to "recipients.approve",
                "walletId" to firstWallet, "id" to pending.id, "expectedRevision" to pending.revision)) }
                .exceptionOrNull() as BusinessServiceError
            assertEquals("independent_review", independent.code)

            val lockedPayout = runCatching { payoutWithRecipient(service, identity, scope.id, pending.id) }
                .exceptionOrNull() as BusinessServiceError
            assertEquals("recipient_pending", lockedPayout.code)
            val grant = mapOf(firstWallet to setOf(BusinessDuty.Recipients, BusinessDuty.ApproveRecipient),
                secondWallet to setOf(BusinessDuty.Recipients, BusinessDuty.ApproveRecipient))
            val (team, browserInvite) = reopened.saveMember(pendingArea,
                BusinessMemberDraft("Example reviewer on web", BusinessRole.Approver, grant))
            control("accept", doc("scope" to scope.id, "invite" to checkNotNull(browserInvite)))
            control("approve-recipient", doc("scope" to scope.id, "walletId" to firstWallet, "recipientId" to pending.id,
                "revision" to pending.revision))

            val visible = reopened.select(team, scope.id, BusinessSection.Recipients, secondWallet)
            val shared = checkNotNull(visible.recipientBook).entries.single()
            assertTrue(shared.usable)
            assertTrue(shared.shared)
            assertEquals(destination, shared.destination)
            assertTrue(runCatching { reopened.proposeRecipient(visible, shared, destination) }.isFailure)
            val payout = payoutWithRecipient(service, identity, scope.id, pending.id)
            assertEquals(destination.address, payout.getJSONObject("batch").getJSONArray("rows").getJSONObject(0).getString("address"))

            val (_, nativeInvite) = reopened.saveMember(team, BusinessMemberDraft("Example Android reviewer", BusinessRole.Approver, grant))
            var profile: BusinessProfile? = null
            val reviewer = BusinessWorkspace(service, { profile }, { profile = it })
            val fragment = checkNotNull(nativeInvite).substringAfter('#')
            val accepted = reviewer.accept(reviewer.open(), BusinessInvitation.parse("#$fragment"))
            val approvedArea = reopened.select(team, scope.id, BusinessSection.Recipients, firstWallet)
            val approved = checkNotNull(approvedArea.recipientBook).entries.single()
            val updated = destination.copy(route = BusinessPaymentRoute.SolPrivate, address = "solana-mainnet:" + "cd".repeat(99))
            val edit = reopened.proposeRecipient(approvedArea, approved, updated)
            val oldReview = reviewer.select(accepted, scope.id, BusinessSection.Recipients, firstWallet)
            val oldRecord = checkNotNull(oldReview.recipientBook).entries.single()
            assertEquals(destination, oldRecord.destination)
            assertEquals(updated, oldRecord.pending?.destination)
            assertFalse(oldRecord.usable)

            val sharedPending = reviewer.select(accepted, scope.id, BusinessSection.Recipients, secondWallet)
            val pendingOtherWallet = checkNotNull(sharedPending.recipientBook).entries.single()
            assertTrue(pendingOtherWallet.shared)
            assertFalse(pendingOtherWallet.usable)
            assertTrue(runCatching { reviewer.approveRecipient(sharedPending, pendingOtherWallet) }.isFailure)

            val localOnly = updated.copy(visibility = RecipientVisibility.Wallet)
            reopened.proposeRecipient(edit, checkNotNull(edit.recipientBook).entries.single(), localOnly)
            val stale = runCatching { reviewer.approveRecipient(oldReview, oldRecord) }.exceptionOrNull() as BusinessServiceError
            assertEquals("record_changed", stale.code)
            val checked = reviewer.select(accepted, scope.id, BusinessSection.Recipients, firstWallet)
            val newRecord = checkNotNull(checked.recipientBook).entries.single()
            val reviewed = reviewer.approveRecipient(checked, newRecord)
            assertEquals(localOnly, reviewed.recipientBook?.entries?.single()?.destination)
            assertEquals(true, reviewed.recipientBook?.entries?.single()?.usable)
            assertTrue(checkNotNull(reviewer.select(accepted, scope.id, BusinessSection.Recipients, secondWallet)
                .recipientBook).entries.isEmpty())
        } finally {
            File(context.noBackupFilesDir, "$alias.sealed").delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        }
    }

    private suspend fun payoutWithRecipient(service: BusinessClient, identity: BusinessIdentity, business: String,
        recipient: String): JSONObject {
        val row = doc("label" to "Example payout line", "amountAtomic" to "1", "recipientId" to recipient)
        return service.command(identity, business, doc("type" to "batch.save", "walletId" to firstWallet,
            "id" to randomBytes(16).hex(), "operationId" to randomBytes(16).hex(),
            "expectedRevision" to 0, "label" to "Example payout", "kind" to "payout", "rows" to JSONArray(listOf(row))))
    }

    @Test
    fun savesReviewsAndQueuesExactBusinessBatchesWithPrivatePayroll() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticBusiness") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-batch-fixture-" + randomBytes(8).hex()
        val service = BusinessClient(client, worker)
        val library = WalletLibrary(WalletVault(context, alias))
        fun workspace(saved: WalletLibrary) = BusinessWorkspace(service, { saved.businessProfile(service.origin) },
            { saved.saveBusinessProfile(service.origin, it) })
        val admin = workspace(library)
        try {
            val created = admin.create(admin.open(), "Example payout workspace")
            val scope = checkNotNull(created.snapshot)
            val identity = checkNotNull(library.businessProfile(service.origin)).identity
            control("seed-batches", doc("scope" to scope.id, "actor" to scope.member.id))
            val payouts = admin.select(created, scope.id, BusinessSection.Payouts, firstWallet)
            val walletA = "u1" + "r".repeat(70)
            val walletB = "u1" + "s".repeat(70)
            val csv = businessBatchCsvHeader + "\r\n" +
                "\"Delivery, first\",ZEC,zec-shielded,$walletA,0.00100001,\r\n" +
                "\"Delivery \"\"second\"\", extra\",ZEC,zec-shielded,$walletB,0.00200002,"
            val input = BusinessBatchInput("Example suppliers", parseBusinessBatchCsv(csv))
            assertEquals("Delivery, first", input.rows[0].label)
            assertEquals("Delivery \"second\", extra", input.rows[1].label)
            assertTrue(runCatching { input.copy(rows = listOf(input.rows[0], input.rows[0])).encode(BusinessBatchKind.Payout) }.isFailure)

            control("drop-next-batch", doc("scope" to scope.id))
            val lost = runCatching { admin.saveBatch(payouts, null, BusinessBatchKind.Payout, input) }.exceptionOrNull() as BusinessServiceError
            assertEquals(503, lost.status)
            val attempt = checkNotNull(library.businessProfile(service.origin)?.batchChange(scope.id, firstWallet, BusinessSection.Payouts))
            val reopened = workspace(WalletLibrary(WalletVault(context, alias)))
            val recovered = reopened.select(reopened.open(), scope.id, BusinessSection.Payouts, firstWallet)
            val draft = checkNotNull(recovered.batches?.selected)
            assertEquals(attempt.batch, draft.id)
            assertEquals(attempt.operation, draft.operationId)
            assertEquals("300003", draft.totals[SwapAsset.Zec])
            assertEquals(listOf(walletA, walletB), draft.rows.map { it.address })
            assertEquals(null, recovered.batches.attempt)

            val review = reopened.reviewBatch(recovered)
            val reviewed = checkNotNull(review.batches?.selected)
            assertEquals("reviewed", reviewed.status)
            assertEquals(identity.publicKey, reviewed.review?.actor)
            service.command(identity, scope.id, doc("type" to "policy.update", "walletId" to firstWallet,
                "expectedRevision" to 0, "limits" to doc("ZEC" to "500000")))
            val stale = runCatching { reopened.queueBatch(review) }.exceptionOrNull() as BusinessServiceError
            assertEquals("review_expired", stale.code)
            val current = reopened.reviewBatch(review)
            assertFalse(current.batches?.selected?.review?.fingerprint == reviewed.review?.fingerprint)
            val queued = reopened.queueBatch(current)
            val batch = checkNotNull(queued.batches?.selected)
            assertEquals("approval-pending", batch.status)
            assertTrue(batch.rows.all { it.status == "awaiting-wallet-proposal" && it.proposalId == null })
            assertEquals(batch.submissionId, reopened.queueBatch(current).batches?.selected?.submissionId)
            val claim = reopened.authorizeBatchItem(queued, batch, batch.rows.first())
            assertTrue(walletIdPattern.matches(claim.proposalId))
            assertEquals(batch.rows.first(), claim.row)

            val payroll = reopened.select(created, scope.id, BusinessSection.Payroll, firstWallet)
            val public = BusinessBatchEntry("Public route", BusinessPaymentRoute.SolPublic, "A".repeat(32), "1")
            assertTrue(runCatching { reopened.saveBatch(payroll, null, BusinessBatchKind.Payroll,
                BusinessBatchInput("Unacceptable payroll", listOf(public))) }.isFailure)
            val private = BusinessBatchEntry("Private route", BusinessPaymentRoute.SolPrivate, "solana-mainnet:" + "ab".repeat(99), "0.001")
            val payrollDraft = reopened.saveBatch(payroll, null, BusinessBatchKind.Payroll, BusinessBatchInput("Example pay run", listOf(private)))
            val queuedPayroll = reopened.queueBatch(reopened.reviewBatch(payrollDraft))
            val payRun = checkNotNull(queuedPayroll.batches?.selected)
            val payee = payRun.rows.single()
            assertEquals(BusinessBatchKind.Payroll, payRun.kind)
            assertEquals(BusinessPaymentRoute.SolPrivate, payee.route)
            val otherWallet = "2".repeat(20)
            val treasury = reopened.select(queuedPayroll, scope.id, BusinessSection.Treasury, otherWallet)
            assertEquals(otherWallet, treasury.walletId)
            val pending = checkNotNull(treasury.treasury).wallets.single { it.wallet.id == firstWallet }.pending
            val payoutLink = pending.single { it.id == batch.id }
            val payrollLink = pending.single { it.id == payRun.id }
            val openedPayout = reopened.openTreasuryBatch(treasury, firstWallet, payoutLink)
            val openedPayroll = reopened.openTreasuryBatch(treasury, firstWallet, payrollLink)
            assertEquals(BusinessSection.Payouts, openedPayout.section)
            assertEquals(BusinessSection.Payroll, openedPayroll.section)
            assertEquals(firstWallet, openedPayroll.walletId)
            assertEquals(batch, openedPayout.batches?.selected)
            assertEquals(payRun, openedPayroll.batches?.selected)
            assertTrue(runCatching { reopened.openTreasuryBatch(treasury, otherWallet, payoutLink) }.isFailure)
            assertTrue(runCatching {
                reopened.openTreasuryBatch(treasury, firstWallet, payoutLink.copy(id = "f".repeat(32)))
            }.isFailure)
            val handoff = BusinessSigningHandoff(scope.id, BusinessSection.Payroll, firstWallet, payRun.id, payRun.kind, payee.id)
            val switched = workspace(WalletLibrary(WalletVault(context, alias)))
            val resumed = switched.resumeSigningHandoff(switched.open(), handoff)
            assertEquals(BusinessSection.Payroll, resumed.section)
            assertEquals(firstWallet, resumed.walletId)
            assertEquals(payRun, resumed.batches?.selected)
            listOf(handoff.copy(wallet = otherWallet), handoff.copy(row = "f".repeat(32)), handoff.copy(batch = batch.id),
                handoff.copy(kind = BusinessBatchKind.Payout), handoff.copy(scope = "f".repeat(32))).forEach { changed ->
                assertTrue(runCatching { switched.resumeSigningHandoff(switched.open(), changed) }.isFailure)
            }
            val authorization = reopened.authorizeBatchItem(queuedPayroll, payRun, payee)
            val payout = BusinessSolanaPayout(payRun, authorization.row, authorization.proposalId)
            val wrongAmount = runCatching { service.command(identity, scope.id, doc("type" to "batch.claimPrivateProposal",
                "walletId" to firstWallet, "id" to payRun.id, "itemId" to payee.id, "intentId" to payee.intent,
                "amountAtomic" to "99999", "address" to payee.address)) }.exceptionOrNull() as BusinessServiceError
            assertEquals("review_expired", wrongAmount.code)
            assertTrue(reopened.claimPrivateBatchItem(queuedPayroll, payout))
            assertFalse(admin.claimPrivateBatchItem(queuedPayroll, payout))
            val reserved = admin.authorizeBatchItem(queuedPayroll, payRun, payee)
            assertEquals("approval-pending", reserved.row.status)
            assertEquals(authorization.proposalId, reserved.row.proposalId)
            assertTrue(reopened.select(created, scope.id, BusinessSection.Payouts, firstWallet)
                .batches?.entries?.none { it.kind == BusinessBatchKind.Payroll } == true)
        } finally {
            File(context.noBackupFilesDir, "$alias.sealed").delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        }
    }

    @Test
    fun expenseClaimsRecoverAcrossClientsAndOpenOneBoundReimbursement() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticBusiness") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-expense-fixture-" + randomBytes(8).hex()
        val service = BusinessClient(client, worker)
        fun workspace() = WalletLibrary(WalletVault(context, alias)).let { library ->
            BusinessWorkspace(service, { library.businessProfile(service.origin) }, { library.saveBusinessProfile(service.origin, it) })
        }
        val admin = workspace()
        try {
            val created = admin.create(admin.open(), "Example expense Business")
            val scope = checkNotNull(created.snapshot)
            control("seed-batches", doc("scope" to scope.id, "actor" to scope.member.id))
            val (_, invitation) = admin.saveMember(created, BusinessMemberDraft("Example web reviewer", BusinessRole.Approver,
                mapOf(firstWallet to setOf(BusinessDuty.Expenses, BusinessDuty.ReviewExpense, BusinessDuty.SubmitExpense))))
            control("accept", doc("scope" to scope.id, "invite" to checkNotNull(invitation)))
            fun review(claim: BusinessExpense, action: String, reason: String? = null, expected: Int = 200) =
                control("web-expense-review", doc("scope" to scope.id, "walletId" to firstWallet, "id" to claim.id,
                    "action" to action, "expectedRevision" to claim.revision, "reason" to reason), expected)

            val receipt = BusinessExpenseReceipt(BusinessReceiptType.Pdf, "%PDF-1.7\nSynthetic example\n%%EOF".encodeToByteArray().base64())
            val input = BusinessExpenseInput("Example supplies", address = "u1" + "r".repeat(70), amount = "0.00100001", receipt = receipt)
            val terms = input.terms()
            val expenses = admin.select(created, scope.id, BusinessSection.Expenses, firstWallet)
            assertEquals(emptyList<BusinessExpense>(), expenses.expenses?.rows)
            assertTrue(runCatching { input.copy(receipt = null).terms() }.isFailure)
            assertTrue(runCatching { BusinessExpenseReceipt.read(doc("type" to "application/pdf",
                "data" to ByteArray(businessReceiptLimit + 1).base64())) }.isFailure)

            control("drop-next-expense", doc("scope" to scope.id))
            val lost = runCatching { admin.submitExpense(expenses, null, terms) }.exceptionOrNull() as BusinessServiceError
            assertEquals(503, lost.status)
            val persisted = checkNotNull(WalletLibrary(WalletVault(context, alias)).businessProfile(service.origin)?.expenseChange(scope.id, firstWallet))
            val reopened = workspace()
            val recovered = reopened.select(reopened.open(), scope.id, BusinessSection.Expenses, firstWallet)
            val claim = checkNotNull(recovered.expenses?.selected)
            assertEquals(persisted.operation, claim.operation)
            assertEquals(persisted.id, claim.id)
            assertEquals("100001", claim.amount)
            assertEquals(null, recovered.expenses.attempt)
            assertTrue(runCatching { reopened.decideExpense(recovered, claim, BusinessExpenseStatus.Approved, "") }.isFailure)
            assertEquals(receipt, BusinessExpenseReceipt.read(review(claim, "receipt").getJSONObject("receipt")))
            val inspected = reopened.inspectExpenseReceipt(recovered, claim)
            val shown = checkNotNull(inspected.expenses?.receipt)
            val file = File.createTempFile("synthetic-receipt", ".pdf", context.cacheDir)
            try {
                writeBusinessExpenseReceipt(context.contentResolver, Uri.fromFile(file), reopened.verifiedExpenseReceipt(inspected, shown))
                assertTrue(receipt.bytes().contentEquals(file.readBytes()))
            } finally {
                file.delete()
            }
            review(claim, "returned", "Add a reference")
            review(claim, "approved", expected = 409)
            assertTrue(runCatching { reopened.verifiedExpenseReceipt(inspected, shown) }.isFailure)
            val returned = reopened.openExpense(recovered, claim.id)
            val prior = checkNotNull(returned.expenses?.selected)
            assertEquals(BusinessExpenseStatus.Returned, prior.status)
            assertEquals("Add a reference", prior.history.last().reason)
            val updated = reopened.submitExpense(returned, prior, terms.copy(description = "Example supplies, reference A"))
            val corrected = checkNotNull(updated.expenses?.selected)
            assertEquals(claim.id, corrected.id)
            assertEquals(3L, corrected.revision)
            review(corrected, "approved")
            val approvedPage = reopened.openExpense(updated, claim.id)
            val approved = checkNotNull(approvedPage.expenses?.selected)
            val payout = reopened.reimburseExpense(approvedPage, approved)
            val reimbursement = checkNotNull(payout.batches?.selected)
            assertEquals(BusinessSection.Payouts, payout.section)
            assertEquals(approved.reimbursementId(), reimbursement.id)
            assertEquals(approved.id, reimbursement.expenseId)
            assertEquals("draft", reimbursement.status)
            assertFalse(reimbursement.termsEditable)
            assertEquals(approved.amount, reimbursement.rows.single().amount)
            assertEquals(approved.address, reimbursement.rows.single().address)
            assertEquals(reimbursement, reopened.reimburseExpense(approvedPage, approved).batches?.selected)
            val queued = reopened.queueBatch(reopened.reviewBatch(payout))
            assertEquals("awaiting-wallet-proposal", queued.batches?.selected?.rows?.single()?.status)
            val pending = reopened.openExpense(approvedPage, claim.id).expenses?.selected
            assertEquals(BusinessExpenseStatus.ReimbursementPending, pending?.status)
            assertEquals(reimbursement.id, pending?.reimbursement)

            val fromWeb = randomBytes(16).hex()
            control("web-expense-submit", terms.encode().apply {
                put("scope", scope.id)
                put("walletId", firstWallet)
                put("id", fromWeb)
                put("operationId", randomBytes(16).hex())
            })
            val webList = reopened.select(approvedPage, scope.id, BusinessSection.Expenses, firstWallet)
            val androidReview = reopened.openExpense(webList, fromWeb)
            val webClaim = checkNotNull(androidReview.expenses?.selected)
            val denied = reopened.decideExpense(androidReview, webClaim, BusinessExpenseStatus.Rejected, "Duplicate claim")
            assertEquals(BusinessExpenseStatus.Rejected, denied.expenses?.selected?.status)
            assertEquals("Duplicate claim", denied.expenses?.selected?.history?.last()?.reason)
        } finally {
            File(context.noBackupFilesDir, "$alias.sealed").delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        }
    }

    @Test
    fun payoutSchedulesRecoverAndCreateOneReviewableDraft() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("syntheticBusiness") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-schedule-fixture-" + randomBytes(8).hex()
        val service = BusinessClient(client, worker)
        fun workspace() = WalletLibrary(WalletVault(context, alias)).let { library ->
            BusinessWorkspace(service, { library.businessProfile(service.origin) }, { library.saveBusinessProfile(service.origin, it) })
        }
        val admin = workspace()
        try {
            val created = admin.create(admin.open(), "Example scheduling Business")
            val scope = checkNotNull(created.snapshot)
            control("seed-batches", doc("scope" to scope.id, "actor" to scope.member.id))
            val payouts = admin.select(created, scope.id, BusinessSection.Payouts, firstWallet)
            val second = checkNotNull(payouts.snapshot).wallets.first { it.id != firstWallet }.id
            assertTrue(runCatching { admin.openSchedules(admin.select(created, scope.id, BusinessSection.Payouts, second)) }.isFailure)
            val input = BusinessBatchInput("Example reusable payout", listOf(BusinessBatchEntry("Example supplier",
                BusinessPaymentRoute.ZecShielded, "u1" + "r".repeat(70), "0.00100001")))
            val templatePage = admin.saveBatch(payouts, null, BusinessBatchKind.Template, input)
            val template = checkNotNull(templatePage.batches?.selected)
            val (_, invitation) = admin.saveMember(created, BusinessMemberDraft("Example web preparer", BusinessRole.Preparer,
                mapOf(firstWallet to setOf(BusinessDuty.Payouts, BusinessDuty.Schedules))))
            control("accept", doc("scope" to scope.id, "invite" to checkNotNull(invitation)))

            val schedules = admin.openSchedules(admin.select(created, scope.id, BusinessSection.Payouts, firstWallet))
            val later = BusinessScheduleTerms(template.id, nowMillis() + 30 * 60_000, BusinessScheduleCadence.Weekly)
            control("drop-next-schedule", doc("scope" to scope.id))
            val lost = runCatching { admin.saveSchedule(schedules, later) }.exceptionOrNull() as BusinessServiceError
            assertEquals(503, lost.status)
            val reopened = workspace()
            val recovered = reopened.openSchedules(reopened.select(reopened.open(), scope.id, BusinessSection.Payouts, firstWallet))
            val recoveredBook = checkNotNull(recovered.batches?.schedules)
            val original = recoveredBook.rows.single()
            assertEquals(later.firstAt, original.nextAt)
            assertEquals(null, recoveredBook.attempt)
            val duplicate = reopened.saveSchedule(recovered, later)
            assertEquals(listOf(original.id), duplicate.batches?.schedules?.rows?.map { it.id })
            val browser = control("web-schedules", doc("scope" to scope.id, "walletId" to firstWallet)).getJSONArray("records")
            assertEquals(original, BusinessSchedule.read(browser.getJSONObject(0), firstWallet))

            val paused = reopened.changeSchedule(duplicate, original, BusinessScheduleStatus.Paused)
            val pausedItem = checkNotNull(paused.batches?.schedules).rows.single()
            assertEquals(BusinessScheduleStatus.Paused, pausedItem.status)
            assertEquals(null, reopened.runSchedule(paused, pausedItem).batches?.selected)
            val resumed = reopened.changeSchedule(paused, pausedItem, BusinessScheduleStatus.Active)
            val resumedItem = checkNotNull(resumed.batches?.schedules).rows.single()
            val cancelled = reopened.changeSchedule(resumed, resumedItem, BusinessScheduleStatus.Cancelled)
            assertEquals(BusinessScheduleStatus.Cancelled, cancelled.batches?.schedules?.rows?.single()?.status)
            assertTrue(runCatching { reopened.changeSchedule(cancelled, cancelled.batches!!.schedules!!.rows.single(),
                BusinessScheduleStatus.Active) }.isFailure)

            val soon = BusinessScheduleTerms(template.id, nowMillis() + 3_000, BusinessScheduleCadence.Daily)
            val createdSoon = reopened.saveSchedule(cancelled, soon)
            val originalSoon = checkNotNull(createdSoon.batches?.schedules).rows.first()
            val afterAlarm = withTimeout(15_000) {
                var refreshed = reopened.openSchedules(createdSoon)
                while (refreshed.batches?.schedules?.rows?.firstOrNull { it.id == originalSoon.id }?.periods != 1L) {
                    delay(200)
                    refreshed = reopened.openSchedules(createdSoon)
                }
                refreshed
            }
            val replay = reopened.runSchedule(createdSoon, originalSoon)
            val first = checkNotNull(replay.batches?.selected)
            assertEquals("draft", first.status)
            assertEquals(originalSoon.batchFor(soon.firstAt), first.id)
            assertEquals("100001", first.totals[SwapAsset.Zec])
            assertTrue(first.rows.all { it.intent == null && it.proposalId == null })
            val after = checkNotNull(afterAlarm.batches?.schedules?.rows?.firstOrNull { it.id == originalSoon.id })
            assertEquals(soon.firstAt + soon.cadence.millis, after.nextAt)
            assertEquals(first, reopened.openScheduledDraft(afterAlarm, after).batches?.selected)
            val edited = reopened.saveBatch(replay, first, BusinessBatchKind.Payout, input.copy(label = "Example adjusted draft"))
            assertEquals(edited.batches?.selected, reopened.openScheduledDraft(afterAlarm, after).batches?.selected)
            val listed = reopened.select(reopened.open(), scope.id, BusinessSection.Payouts, firstWallet)
            assertEquals(1, listed.batches?.entries?.count { it.id == first.id })

            val manualTerms = BusinessScheduleTerms(template.id, nowMillis() + 3_000, BusinessScheduleCadence.Weekly)
            val beforeManual = reopened.saveSchedule(afterAlarm, manualTerms)
            val manualSchedule = checkNotNull(beforeManual.batches?.schedules).rows.first()
            control("hold-schedule-alarm", doc("scope" to scope.id))
            delay((manualTerms.firstAt - nowMillis()).coerceAtLeast(0) + 100)
            val manual = checkNotNull(reopened.runSchedule(beforeManual, manualSchedule).batches?.selected)
            assertEquals(manualSchedule.batchFor(manualTerms.firstAt), manual.id)
            assertEquals("draft", manual.status)
            assertEquals(manual, reopened.runSchedule(beforeManual, manualSchedule).batches?.selected)
        } finally {
            File(context.noBackupFilesDir, "$alias.sealed").delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        }
    }

    @Test
    fun sendsOneQueuedZcashItemThroughTheExistingTwoSignerWallet() = runBlocking(Dispatchers.IO) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("syntheticBusinessZec") == "1")
        val expenseCase = args.getString("syntheticExpenseReimbursement") == "1"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-business-zec-fixture-" + randomBytes(8).hex()
        val service = BusinessClient(client, worker)
        val library = WalletLibrary(WalletVault(context, alias))
        val workspace = BusinessWorkspace(service, { library.businessProfile(service.origin) },
            { library.saveBusinessProfile(service.origin, it) })
        val rules = WalletRules(2, 2, WalletNetwork.Mainnet)
        val secret = randomBytes(32).base64Url()
        val group = RelayAuth.namespace(RelayAuth.credential(secret))
        val light = LightWallet(client, "http://127.0.0.1:18808/".toHttpUrl(), WalletNetwork.Mainnet)
        val scanner = ChainScan(group, light)
        val first = SharedWallet({}, businessRecord(group, secret, "Example payout wallet", rules, 1), client, worker)
        val second = SharedWallet({}, businessRecord(group, secret, "Example payout wallet", rules, 0), client, worker)
        try {
            light.verifyNetwork()
            val created = workspace.create(workspace.open(), "Example payout signing Business")
            val scope = checkNotNull(created.snapshot)
            control("seed-batches", doc("scope" to scope.id, "actor" to scope.member.id, "walletId" to group))
            val firstSetup = WalletSetup(first, light::height)
            val secondSetup = WalletSetup(second, light::height)
            first.relay.awaitSnapshot()
            second.relay.awaitSnapshot()
            verifyTwoDeviceWallet(first, firstSetup, second, secondSetup)
            val signingWallet = checkNotNull(firstSetup.advance(first.records()).wallet)
            val fund = Request.Builder().url("http://127.0.0.1:18808/fund")
                .post(signingWallet.getString("orchard_fvk").toRequestBody()).build()
            client.newCall(fund).execute().use { assertTrue(it.isSuccessful) }
            assertEquals(1_000_000L, scanner.sync(signingWallet).getLong("spendable"))

            val recipient = RustEngine.document("accountNew", "mainnet").getString("address")
            val draftPage = if (expenseCase) expenseReimbursement(workspace, created, scope.id, group, recipient) else {
                val input = BusinessBatchInput("Example approved payout",
                    listOf(BusinessBatchEntry("Synthetic supplier", BusinessPaymentRoute.ZecShielded, recipient, "0.001")))
                val selected = workspace.select(created, scope.id, BusinessSection.Payouts, group)
                workspace.saveBatch(selected, null, BusinessBatchKind.Payout, input)
            }
            val ready = workspace.queueBatch(workspace.reviewBatch(draftPage))
            val batch = checkNotNull(ready.batches?.selected)
            val row = batch.rows.single()
            val authorized = workspace.authorizeBatchItem(ready, batch, row)
            val payout = BusinessZecDraft(batch, authorized.row, authorized.proposalId)

            val proposer = WalletPayments(first, scanner, light)
            val approver = WalletPayments(second, scanner, light)
            val draft = proposer.prepareBusiness(payout, first.records(), signingWallet)
            assertEquals(100_000L, draft.review.amount)
            assertEquals(recipient, draft.review.recipients.single().to)
            assertEquals(authorized.proposalId, draft.review.id)
            assertEquals(authorized, workspace.authorizeBatchItem(ready, batch, row))
            assertTrue(first.relay.acquire("sessions/${authorized.proposalId}", ttlMillis = 30_000))
            proposer.request(draft, first.records(), signingWallet)
            withTimeout(8_000) {
                while (proposer.existingBusiness(payout, first.records(), signingWallet) == null) delay(100)
                while (approver.items(second.records(), signingWallet).none { it.canApprove }) delay(100)
            }
            proposer.request(draft, first.records(), signingWallet)
            assertEquals(listOf(authorized.proposalId), first.records().paymentIds())
            proposer.approve(draft.review, first.records(), signingWallet)
            approver.approve(draft.review, second.records(), signingWallet)
            withTimeout(12_000) {
                while (proposer.items(first.records(), signingWallet).none { it.canBuildProof }) {
                    proposer.advance(first.records(), signingWallet)
                    approver.advance(second.records(), signingWallet)
                    delay(100)
                }
            }
            proposer.proveAndSubmitForFixture(first, draft.review, signingWallet)
            scanner.sync(signingWallet)
            assertTrue(scanner.confirmed(draft.review.txid))
            if (expenseCase) {
                val before = runCatching { workspace.reconcileBatch(ready) }.exceptionOrNull() as BusinessServiceError
                assertEquals("settlement_unavailable", before.code)
                control("expense-settlement", doc("scope" to scope.id, "walletId" to group, "batchId" to batch.id,
                    "intentId" to row.intent, "address" to row.address, "amountAtomic" to row.amount, "txid" to draft.review.txid))
                val settled = workspace.reconcileBatch(ready)
                assertEquals("settled", settled.batches?.selected?.status)
                assertEquals(draft.review.txid, settled.batches?.selected?.rows?.single()?.settlementId)
                val claims = workspace.select(settled, scope.id, BusinessSection.Expenses, group)
                val reimbursed = workspace.openExpense(claims, checkNotNull(batch.expenseId)).expenses?.selected
                assertEquals(BusinessExpenseStatus.Reimbursed, reimbursed?.status)
                assertEquals(draft.review.txid, reimbursed?.settlement)
            }
        } finally {
            first.relay.close()
            second.relay.close()
            scanner.close()
            File(context.noBackupFilesDir, "$alias.sealed").delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        }
    }

    private suspend fun expenseReimbursement(workspace: BusinessWorkspace, created: BusinessPage, business: String,
        wallet: String, recipient: String): BusinessPage {
        val (_, invitation) = workspace.saveMember(created, BusinessMemberDraft("Example reimbursement reviewer", BusinessRole.Approver,
            mapOf(wallet to setOf(BusinessDuty.Expenses, BusinessDuty.ReviewExpense))))
        control("accept", doc("scope" to business, "invite" to checkNotNull(invitation)))
        val receipt = BusinessExpenseReceipt(BusinessReceiptType.Pdf, "%PDF-1.7\nSynthetic receipt".encodeToByteArray().base64())
        val entry = BusinessExpenseInput("Example reimbursement", address = recipient, amount = "0.001", receipt = receipt)
        val claims = workspace.select(created, business, BusinessSection.Expenses, wallet)
        val submitted = workspace.submitExpense(claims, null, entry.terms())
        val claim = checkNotNull(submitted.expenses?.selected)
        control("web-expense-review", doc("scope" to business, "walletId" to wallet, "id" to claim.id,
            "action" to "approved", "expectedRevision" to claim.revision))
        val approved = workspace.openExpense(submitted, claim.id)
        return workspace.reimburseExpense(approved, checkNotNull(approved.expenses?.selected))
    }

    private fun businessRecord(group: String, secret: String, name: String, rules: WalletRules, seat: Int,
        plan: BusinessWalletCreation? = null): JSONObject {
        val (key, signer) = SeatSigner.generate()
        val box = RustEngine.document("boxKeypair")
        val local = doc("uid" to randomBytes(16).hex(), "signerName" to "Example signer", "version" to 3,
            "signPk" to key, "signSk" to signer, "boxPk" to box.getString("pk"), "boxSk" to box.getString("sk"))
        plan?.let { local.put(businessWalletSetupField, it.encode()) }
        return doc("group" to group, "key" to secret, "seat" to seat, "password" to "", "walletName" to name,
            "relayUrl" to worker.toString(), "creating" to (seat == 1), "rules" to rules.writeTo(JSONObject()),
            "pins" to JSONObject(), "local" to local)
    }

    private suspend fun verifyTwoDeviceWallet(first: SharedWallet, firstSetup: WalletSetup, second: SharedWallet,
        secondSetup: WalletSetup) {
        withTimeout(25_000) {
            while (true) {
                val left = firstSetup.advance(first.records())
                val right = secondSetup.advance(second.records())
                if (left.canConfirm && right.canConfirm) {
                    assertEquals(left.number, right.number)
                    firstSetup.confirm(checkNotNull(left.number), first.records())
                    secondSetup.confirm(checkNotNull(right.number), second.records())
                }
                val address = left.wallet?.text("address")
                if (address != null && right.wallet?.text("address") != null) {
                    assertTrue(address.startsWith("u1"))
                    assertEquals(address, right.wallet.text("address"))
                    break
                }
                delay(120)
            }
        }
    }

    @Test
    fun businessTorReaderStaysHiddenWhenTheServiceDisablesIt(): Unit = runBlocking(Dispatchers.IO) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("syntheticBusiness") == "1" && arguments.getString("businessFixtureNetwork") != "devnet")
        val (admin, scope, identity, alias) = torFixtureBusiness()
        try {
            assertFalse(admin.client.torAccessOffered(scope))
            assertNull(businessTorReaderOrigin(admin.client.origin))
            assertThrows(WalletFlowError::class.java) { admin.torAccessRequest(scope) }
            val disabled = assertThrows(BusinessTorReadError::class.java) {
                client.newCall(businessAccessCountRequest(worker, identity, scope)).execute().use(::businessAccessCount)
            }
            assertEquals("This service does not offer Business reads through Tor.", disabled.message)
        } finally {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }

    @Test
    fun devnetBusinessTorReaderReturnsTheSignedAssignedWalletCount(): Unit = runBlocking(Dispatchers.IO) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("syntheticBusiness") == "1" && arguments.getString("businessFixtureNetwork") == "devnet")
        val (admin, scope, identity, alias) = torFixtureBusiness()
        try {
            assertTrue(admin.client.torAccessOffered(scope))
            val signed = businessAccessCountRequest(worker, identity, scope)
            assertEquals(2, client.newCall(signed).execute().use(::businessAccessCount))
            assertThrows(BusinessTorReadError::class.java) { client.newCall(signed).execute().use(::businessAccessCount) }
            val altered = signed.newBuilder().header("x-zigs-nonce", randomBytes(16).hex()).build()
            assertThrows(BusinessTorReadError::class.java) { client.newCall(altered).execute().use(::businessAccessCount) }
            val outsider = businessAccessCountRequest(worker, BusinessIdentity.create(), scope)
            assertThrows(BusinessTorReadError::class.java) { client.newCall(outsider).execute().use(::businessAccessCount) }
            val write = signed.newBuilder().post(doc("type" to "business.snapshot").toString().toRequestBody()).build()
            client.newCall(write).execute().use { assertEquals(405, it.code) }
            assertThrows(WalletFlowError::class.java) { admin.torAccessRequest(scope) }
        } finally {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }

    private data class TorFixtureBusiness(val admin: BusinessWorkspace, val scope: String,
        val identity: BusinessIdentity, val alias: String)

    private suspend fun torFixtureBusiness(): TorFixtureBusiness {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "zigs-business-tor-fixture-" + randomBytes(8).hex()
        val bridge = BusinessClient(client, worker)
        val library = WalletLibrary(WalletVault(context, alias))
        val admin = BusinessWorkspace(bridge, { library.businessProfile(bridge.origin) },
            { library.saveBusinessProfile(bridge.origin, it) })
        val scope = checkNotNull(admin.create(admin.open(), "Example Tor treasury").snapshot).id
        val identity = checkNotNull(library.businessProfile(bridge.origin)).identity
        control("seed", doc("scope" to scope, "actor" to identity.publicKey))
        return TorFixtureBusiness(admin, scope, identity, alias)
    }

    private fun control(path: String, data: JSONObject, expected: Int = 200): JSONObject {
        val request = Request.Builder().url(fixture + path).post(data.toString().toRequestBody()).build()
        return client.newCall(request).execute().use {
            assertEquals(expected, it.code)
            JSONObject(checkNotNull(it.body).string())
        }
    }
}
