package app.zigs.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun SavedWalletTiles(wallets: List<SavedWallet>, open: (String) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 660.dp && wallets.size > 1) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            wallets.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { wallet ->
                        key(wallet.id) { SavedWalletTile(wallet, Modifier.weight(1f)) { open(wallet.id) } }
                    }
                    if (row.size < columns) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun SavedWalletTile(wallet: SavedWallet, modifier: Modifier, open: () -> Unit) {
    val ink = Color(0xfff0e2d3)
    val quiet = Color(0xffd5c6b7)
    val opening = LocalWalletOpening.current
    val press = remember(wallet.id, opening) { WalletOpeningTilePress() }
    var artworkReady by remember(wallet.artwork) { mutableStateOf(false) }
    val pointer = if (opening != null && artworkReady) press.modifier() else Modifier
    Surface(onClick = {
        press.consume()?.let { opening?.select(wallet, it) }
        open()
    }, modifier = modifier.then(pointer).semantics { role = Role.Button }, shape = RoundedCornerShape(14.dp),
        color = Color(0xff191817), contentColor = ink, shadowElevation = 2.dp) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val cardWidth = maxWidth
            Box(Modifier.fillMaxWidth().heightIn(min = cardWidth * .45f), contentAlignment = Alignment.CenterStart) {
                WalletArtwork(wallet.artwork, WalletArtworkSize.Tile, Modifier.matchParentSize(),
                    onReady = { artworkReady = it }) {
                    Box(Modifier.fillMaxWidth().padding(end = cardWidth * .12f), contentAlignment = Alignment.CenterEnd) {
                        Glyph(R.drawable.zigs_wallet, tint = quiet.copy(alpha = .7f))
                    }
                }
                Column(Modifier.fillMaxWidth(.65f).padding(start = cardWidth * .08f, top = 24.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(wallet.name, style = MaterialTheme.typography.titleLarge)
                    Text(wallet.rules.network.label, color = quiet, style = MaterialTheme.typography.bodySmall)
                    Text(wallet.rules.summary, color = quiet, style = MaterialTheme.typography.bodySmall)
                    if (wallet.businessCreation?.attached == false) {
                        Text("Business setup pending", color = quiet, style = MaterialTheme.typography.bodySmall)
                    }
                    if (wallet.individualPending) {
                        Text("Resume wallet setup", color = quiet, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
