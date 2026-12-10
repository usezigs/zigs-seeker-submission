package app.zigs.android

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class WalletAppearance(val wire: String, val label: String) {
    System("system", "System"), Light("light", "Light"), Dark("dark", "Dark");

    fun dark(systemDark: Boolean): Boolean = when (this) {
        System -> systemDark
        Light -> false
        Dark -> true
    }

    companion object {
        fun read(stored: String?): WalletAppearance = entries.firstOrNull { it.wire == stored } ?: System
    }
}

internal data class WalletDeviceSettings(
    val appearance: WalletAppearance = WalletAppearance.System,
    val confirmationSound: Boolean = false,
    val messageNotifications: Boolean = false,
)

internal class WalletDevicePreferences(context: Context, name: String = "zigs-device-preferences") {
    private val saved = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val mutableSettings = MutableStateFlow(WalletDeviceSettings(
        WalletAppearance.read(saved.getString("appearance", null)), saved.getBoolean("confirmationSound", false),
        saved.getBoolean("messageNotifications", false)))
    val settings = mutableSettings.asStateFlow()

    fun setAppearance(value: WalletAppearance) {
        saved.edit().putString("appearance", value.wire).apply()
        mutableSettings.value = mutableSettings.value.copy(appearance = value)
    }

    fun setConfirmationSound(enabled: Boolean) {
        saved.edit().putBoolean("confirmationSound", enabled).apply()
        mutableSettings.value = mutableSettings.value.copy(confirmationSound = enabled)
    }

    fun setMessageNotifications(enabled: Boolean) {
        saved.edit().putBoolean("messageNotifications", enabled).apply()
        mutableSettings.value = mutableSettings.value.copy(messageNotifications = enabled)
    }

    fun requestedMessagePermission(): Boolean = saved.getBoolean("requestedMessagePermission", false)

    fun recordMessagePermissionRequest() {
        saved.edit().putBoolean("requestedMessagePermission", true).apply()
    }
}

internal data class WalletProviderHosts(val zcash: String, val relay: String)

internal enum class IncomingMemoScope(val label: String) {
    Off("Off"), SavedRequests("Saved requests"), All("All payments"),
}
