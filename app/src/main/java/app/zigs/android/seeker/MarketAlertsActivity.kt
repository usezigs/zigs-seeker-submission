package app.zigs.android.seeker

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.zigs.android.ScreenTitle
import app.zigs.android.WalletAction
import app.zigs.android.WalletDevicePreferences
import app.zigs.android.ZigsTheme

// The widget and notifications open public market data without initializing any wallet or signer.
class MarketAlertsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val appearance = WalletDevicePreferences(application).settings.value.appearance
        setContent {
            ZigsTheme(appearance) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()
                        .verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ScreenTitle("Price alerts", "Check a market price or set a target on this phone.")
                        PriceAlertPanel(standalone = true)
                        WalletAction("Done", primary = false) { finish() }
                    }
                }
            }
        }
    }
}
