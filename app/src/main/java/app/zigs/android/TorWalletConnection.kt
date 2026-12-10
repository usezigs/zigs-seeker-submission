package app.zigs.android

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class TorWalletConnectionState(
    val mode: TorWalletMode = TorWalletMode.Testnet,
    val step: TorCheckStep? = null,
    val wallet: WalletViewModel? = null,
    val error: String? = null,
)

internal class TorWalletConnection(application: Application) : AndroidViewModel(application) {
    private val state = MutableStateFlow(TorWalletConnectionState())
    val status = state.asStateFlow()
    private var reader: TorReader? = null
    private var connection: Job? = null
    private var wallets: ViewModelStore? = null

    fun connect(mode: TorWalletMode, address: String, password: String) {
        if (connection != null) return
        val relay = try {
            torRelayOrigin(address)
        } catch (_: Exception) {
            state.value = TorWalletConnectionState(mode, error = "Enter the HTTPS address of the dedicated Tor wallet relay.")
            return
        }
        if (mode == TorWalletMode.MainnetSetup && password.isBlank()) {
            state.value = TorWalletConnectionState(mode, error = "Enter the mainnet setup relay password.")
            return
        }
        val application = getApplication<Application>()
        val attempt = TorReader(application)
        reader = attempt
        state.value = TorWalletConnectionState(mode, step = TorCheckStep.Connect)
        connection = viewModelScope.launch {
            try {
                val route = attempt.openWallet(relay, mode, password) { step ->
                    state.value = TorWalletConnectionState(mode, step = step)
                }
                val store = ViewModelStore().also { wallets = it }
                val factory = object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T {
                        check(modelClass == WalletViewModel::class.java)
                        return WalletViewModel(application, route, password) as T
                    }
                }
                state.value = TorWalletConnectionState(mode, wallet = ViewModelProvider(store, factory)[WalletViewModel::class.java])
                while (route.active) delay(1_000)
                state.value = TorWalletConnectionState(mode, error = "The Tor connection closed. Reconnect to reopen your Tor wallets.")
            } catch (_: TimeoutCancellationException) {
                state.value = TorWalletConnectionState(mode, error = "The Tor connection timed out. Connect this device again.")
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                val message = when (state.value.step) {
                    TorCheckStep.Connect -> "Zigs could not connect this device to Tor."
                    TorCheckStep.Exit -> "Zigs could not verify the Tor exit."
                    TorCheckStep.Relay -> "Zigs could not verify the mainnet setup relay."
                    TorCheckStep.Zcash -> "Zigs could not verify ${mode.network.label}."
                    TorCheckStep.Solana -> "Zigs could not verify Solana mainnet."
                    else -> "Zigs could not open the Tor wallet."
                }
                state.value = TorWalletConnectionState(mode, error = "$message Check the connection and try again.")
            } finally {
                if (reader === attempt) releaseSession()
            }
        }
    }

    fun disconnect() {
        val running = connection
        releaseSession()
        running?.cancel()
        state.value = TorWalletConnectionState(state.value.mode)
    }

    private fun releaseSession() {
        reader?.close()
        reader = null
        wallets?.clear()
        wallets = null
        connection = null
    }

    override fun onCleared() {
        disconnect()
        super.onCleared()
    }
}
