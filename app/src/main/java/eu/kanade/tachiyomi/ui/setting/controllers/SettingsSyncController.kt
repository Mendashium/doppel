package eu.kanade.tachiyomi.ui.setting.controllers

import android.text.InputType
import android.widget.EditText
import androidx.preference.PreferenceScreen
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import eu.kanade.tachiyomi.ui.setting.SettingsLegacyController
import eu.kanade.tachiyomi.ui.setting.onChange
import eu.kanade.tachiyomi.ui.setting.onClick
import eu.kanade.tachiyomi.ui.setting.preference
import eu.kanade.tachiyomi.ui.setting.preferenceCategory
import eu.kanade.tachiyomi.ui.setting.switchPreference
import eu.kanade.tachiyomi.util.system.launchIO
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.withUIContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import yokai.sync.android.AndroidSyncManager

class SettingsSyncController : SettingsLegacyController() {

    override fun setupPreferenceScreen(screen: PreferenceScreen) = screen.apply {
        title = "Progress Sync"

        val currentConfig = AndroidSyncManager.loadConfig()

        switchPreference {
            key = "yokai_sync_enabled_display"
            title = "Enable Progress Sync"
            summary = "Sync read status, bookmarks, page number, and long-strip position with Windows"
            isPersistent = false
            isChecked = currentConfig.enabled
            onChange { newValue ->
                val enabled = newValue as? Boolean ?: false
                val cfg = AndroidSyncManager.loadConfig()
                AndroidSyncManager.saveConfigAndSync(cfg.copy(enabled = enabled))
                true
            }
        }

        preference {
            key = "yokai_sync_server_url_display"
            title = "Sync Worker URL"
            summary = currentConfig.serverUrl.ifBlank { "Not configured (e.g. https://...workers.dev)" }
            isPersistent = false
            onClick {
                val ctx = activity ?: return@onClick
                val input = EditText(ctx).apply {
                    setText(AndroidSyncManager.loadConfig().serverUrl)
                    hint = "https://yokai-win-sync.<subdomain>.workers.dev"
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                }
                MaterialAlertDialogBuilder(ctx)
                    .setTitle("Sync Worker URL")
                    .setView(input)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val url = input.text.toString().trim()
                        val updated = AndroidSyncManager.loadConfig().copy(serverUrl = url)
                        AndroidSyncManager.saveConfigAndSync(updated)
                        summary = url.ifBlank { "Not configured" }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }

        preference {
            key = "yokai_sync_token_display"
            title = "Device Bearer Key"
            summary = if (currentConfig.bearerToken.isNotBlank()) "Configured (stored privately on device)" else "Tap to paste device key"
            isPersistent = false
            onClick {
                val ctx = activity ?: return@onClick
                val input = EditText(ctx).apply {
                    setText(AndroidSyncManager.loadConfig().bearerToken)
                    hint = "Paste key from register-device.mjs"
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
                MaterialAlertDialogBuilder(ctx)
                    .setTitle("Device Bearer Key")
                    .setMessage("Stored only inside app-private storage.")
                    .setView(input)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val token = input.text.toString().trim()
                        val updated = AndroidSyncManager.loadConfig().copy(bearerToken = token)
                        AndroidSyncManager.saveConfigAndSync(updated)
                        summary = if (token.isNotBlank()) "Configured (stored privately on device)" else "Not configured"
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }

        preferenceCategory {
            title = "Status & Actions"

            val statusPref = preference {
                key = "yokai_sync_status_display"
                title = "Sync Status"
                isPersistent = false
            }

            fun renderStatus() {
                val st = AndroidSyncManager.statusSnapshot()
                val lastSyncStr = if (st.lastSyncAt > 0L) {
                    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(st.lastSyncAt))
                } else {
                    "Never"
                }
                val errSuffix = st.lastError?.let { " | Error: $it" }.orEmpty()
                statusPref.summary =
                    "Pending queue: ${st.pendingOutboxCount} | Seq: ${st.lastSeq} | Last: $lastSyncStr$errSuffix"
            }

            renderStatus()
            AndroidSyncManager.syncEngine.status
                .onEach { renderStatus() }
                .launchIn(viewScope)

            preference {
                key = "yokai_sync_now_action"
                title = "Sync Now"
                summary = "Push queued changes and pull updates from server"
                isPersistent = false
                onClick {
                    viewScope.launchIO {
                        val result = AndroidSyncManager.syncEngine.syncNow()
                        withUIContext {
                            renderStatus()
                            activity?.toast(
                                if (result.isSuccess) {
                                    "Sync complete (seq ${result.getOrNull()?.lastSeq ?: 0})"
                                } else {
                                    "Sync failed: ${result.exceptionOrNull()?.message}"
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
