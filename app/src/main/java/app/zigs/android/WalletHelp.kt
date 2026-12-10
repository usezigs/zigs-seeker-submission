package app.zigs.android

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal data class WalletHelpActions(
    val launchLesson: (GuideLesson) -> Unit,
    val diagnostics: () -> Unit,
    val security: (() -> Unit)?,
    val connection: (() -> Unit)?,
    val networkPrivacy: () -> Unit,
)

@Composable
internal fun WalletHelp(actions: WalletHelpActions) {
    ScreenTitle("Help & support")
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 700.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(3f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    HelpExamples(actions.launchLesson)
                    HelpDiagnostics(actions)
                }
                Column(Modifier.weight(4f)) { HelpGuides(actions.security) }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                HelpExamples(actions.launchLesson)
                HelpDiagnostics(actions)
                HelpGuides(actions.security)
            }
        }
    }
}

@Composable
private fun HelpExamples(open: (GuideLesson) -> Unit) {
    SettingsPanel("How Zigs works") {
        QuietText("Explore examples with practice wallets.")
        SettingsLink("Try the privacy example", { open(GuideLesson.PaymentPrivacy) }, "Compare shielded and transparent recipients.")
        SettingsLink("Deposit privacy", { open(GuideLesson.DepositPrivacy) }, "See what the sending address reveals.")
        SettingsLink("Device approvals", { open(GuideLesson.Approvals) }, "See how two devices can approve together.")
        SettingsLink("Recover a device", { open(GuideLesson.Recovery) }, "Compare copying a share and restoring an original.")
    }
}

@Composable
private fun HelpGuides(security: (() -> Unit)?) {
    SettingsPanel("Guides & frequently asked questions") {
        QuietText("Payments, recovery, privacy and troubleshooting. Available offline.")
        security?.let { SettingsLink("Security & access", it, "Check signing devices and recovery files.") }
        SettingsDisclosure("Payments and approvals") {
            for (question in paymentQuestions) HelpQuestion(question)
        }
        SettingsDisclosure("Swaps and wallet recovery") {
            for (question in walletOperationQuestions) HelpQuestion(question)
        }
        SettingsDisclosure("Privacy, networks and security") {
            for (question in privacyQuestions) HelpQuestion(question)
        }
    }
}

@Composable
private fun HelpQuestion(question: GuideFact) {
    SettingsDisclosure(question.label) { QuietText(question.value) }
}

@Composable
private fun HelpDiagnostics(actions: WalletHelpActions) {
    SettingsPanel("Diagnostics") {
        SettingsLink("View diagnostics", actions.diagnostics, "Inspect and copy a fixed list of app facts.")
        SettingsLink("Privacy & network", actions.networkPrivacy, "Check a connection through Tor.")
        actions.connection?.let { SettingsLink("Connection settings", it) }
    }
}

@Composable
internal fun WalletDiagnosticsScreen(page: WalletPage) {
    val facts = walletDiagnosticFacts(page, Build.VERSION.SDK_INT)
    ScreenTitle("Diagnostics")
    SettingsPanel("About this report") {
        QuietText("Zigs sends nothing. The report excludes wallet and device names, addresses, balances, keys and messages.")
        if (!page.started) QuietText("Open a wallet to include its sync and approval information.")
        CopyAction(walletDiagnosticReport(facts), "Copy diagnostics", sensitive = false)
    }
    SettingsPanel("App and wallet status") {
        for (fact in facts) WalletFact(fact.label, fact.value)
    }
}

@Composable
internal fun WalletGuideLesson(lesson: GuideLesson) {
    var selection by rememberSaveable(lesson) { mutableIntStateOf(0) }
    val outcomes = lesson.outcomes()
    val outcome = outcomes[selection]
    ScreenTitle(lesson.question, lesson.prompt)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 700.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(3f)) {
                    LessonChoices(lesson, outcomes, selection) { selection = it }
                }
                Column(Modifier.weight(5f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    LessonOutcome(lesson, outcome)
                    LessonBoundaries(lesson)
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                LessonChoices(lesson, outcomes, selection) { selection = it }
                LessonOutcome(lesson, outcome)
                LessonBoundaries(lesson)
            }
        }
    }
}

@Composable
private fun LessonChoices(lesson: GuideLesson, outcomes: List<GuideOutcome>, selected: Int, choose: (Int) -> Unit) {
    val label = when (lesson) {
        GuideLesson.PaymentPrivacy -> "Recipient type"
        GuideLesson.DepositPrivacy -> "Source type"
        GuideLesson.Approvals -> "Approval examples"
        GuideLesson.Recovery -> "Recovery examples"
    }
    SettingsPanel(label) {
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            outcomes.forEachIndexed { index, outcome ->
                val checked = index == selected
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(checked, role = Role.RadioButton) { choose(index) },
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(checked, onClick = null)
                    Text(outcome.choice, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
private fun LessonOutcome(lesson: GuideLesson, outcome: GuideOutcome) {
    val icon = when (lesson) {
        GuideLesson.PaymentPrivacy, GuideLesson.DepositPrivacy -> R.drawable.zigs_zec
        GuideLesson.Approvals -> R.drawable.zigs_approvals
        GuideLesson.Recovery -> R.drawable.zigs_security
    }
    WalletPanel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(icon, tint = MaterialTheme.colorScheme.onSurface)
                Text(outcome.title, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.titleLarge)
            }
            QuietText(outcome.explanation)
            for (fact in outcome.facts) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(fact.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(fact.value, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                        textAlign = TextAlign.End)
                }
            }
        }
    }
}

@Composable
private fun LessonBoundaries(lesson: GuideLesson) {
    SettingsPanel("What to keep in mind") {
        QuietText(when (lesson) {
            GuideLesson.PaymentPrivacy -> "The public chain always shows the transaction, timing, fee, expiry and action count. Wallet readers can see shared payment details, and service providers can observe connection and request metadata."
            GuideLesson.DepositPrivacy -> "The transaction, fee and timing are visible with either source. The sender knows what they sent. Authorized readers of the receiving wallet can see the deposit."
            GuideLesson.Approvals -> "An available device must review and approve before it counts. A submitted transaction still awaits network confirmation."
            GuideLesson.Recovery -> "A saved-file label records a claim. Use Check recovery file to verify the original share against the wallet."
        })
    }
}
