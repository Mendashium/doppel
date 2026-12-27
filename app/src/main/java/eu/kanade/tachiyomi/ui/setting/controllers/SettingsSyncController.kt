package eu.kanade.tachiyomi.ui.setting.controllers

import android.app.Activity
import android.content.Intent
import android.text.InputType
import android.widget.EditText
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.CaptureActivity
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
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import yokai.sync.android.AndroidSyncManager

class SettingsSyncController : SettingsLegacyController() {

    private var enabledSwitchPref: SwitchPreferenceCompat? = null
    private var serverUrlPref: Preference? = null
    private var tokenPref: Preference? = null

    @Serializable
    private data class QrPairingPayload(
        val url: String = "",
        val token: String = "",
    )

    override fun setupPreferenceScreen(screen: PreferenceScreen) = screen.apply {
        title = "Progress & Library Sync"

        val currentConfig = AndroidSyncManager.loadConfig()

        enabledSwitchPref = switchPreference {
            key = "yokai_sync_enabled_display"
            title = "Enable Sync"
            summary = "Sync library, categories, read status, bookmarks, and long-strip position"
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
            key = "yokai_sync_scan_qr_action"
            title = "Scan Pairing QR Code"
            summary = "Scan the QR code printed by server/scripts/setup.mjs"
            isPersistent = false
            onClick {
                val ctx = activity ?: return@onClick
                val intent = Intent(ctx, CaptureActivity::class.java).apply {
                    putExtra(Intents.Scan.PROMPT_MESSAGE, "Point camera at the Doppel Sync QR code")
                    putExtra(Intents.Scan.BEEP_ENABLED, false)
                }
                startActivityForResult(intent, REQUEST_CODE_QR_PAIRING)
            }
        }

        serverUrlPref = preference {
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
                        refreshSummaryFields()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }

        tokenPref = preference {
            key = "yokai_sync_token_display"
            title = "Device Bearer Key"
            summary = if (currentConfig.bearerToken.isNotBlank()) "Configured (stored privately on device)" else "Tap to paste device key"
            isPersistent = false
            onClick {
                val ctx = activity ?: return@onClick
                val input = EditText(ctx).apply {
                    setText(AndroidSyncManager.loadConfig().bearerToken)
                    hint = "Paste key from setup.mjs or register-device.mjs"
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
                        refreshSummaryFields()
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

            preference {
                key = "yokai_sync_reset_action"
                title = "Reset Local Sync Queue"
                summary = "Clear pending outbox and sync cursors (keeps library and reading progress)"
                isPersistent = false
                onClick {
                    val ctx = activity ?: return@onClick
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle("Reset local sync queue?")
                        .setMessage("Clears queued changes and resets sync cursors so the next sync cleanly re-scans library entries. Your manga and reading progress stay untouched.")
                        .setPositiveButton("Reset") { _, _ ->
                            viewScope.launchIO {
                                AndroidSyncManager.syncEngine.resetLocalSyncState()
                                withUIContext {
                                    renderStatus()
                                    activity?.toast("Local sync queue reset")
                                }
                            }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CODE_QR_PAIRING || resultCode != Activity.RESULT_OK) return
        val raw = data?.getStringExtra(Intents.Scan.RESULT)?.trim() ?: return

        val parsed = runCatching {
            pairingJson.decodeFromString(QrPairingPayload.serializer(), raw)
        }.getOrNull()

        if (parsed == null || parsed.url.isBlank() || parsed.token.isBlank()) {
            activity?.toast("Invalid Doppel pairing QR code")
            return
        }

        val updated = AndroidSyncManager.loadConfig().copy(
            serverUrl = parsed.url.trim(),
            bearerToken = parsed.token.trim(),
            enabled = true,
        )
        AndroidSyncManager.saveConfigAndSync(updated)
        refreshSummaryFields()
        activity?.toast("Paired with ${parsed.url} and started sync")
    }

    private fun refreshSummaryFields() {
        val cfg = AndroidSyncManager.loadConfig()
        enabledSwitchPref?.isChecked = cfg.enabled
        serverUrlPref?.summary = cfg.serverUrl.ifBlank { "Not configured (e.g. https://...workers.dev)" }
        tokenPref?.summary = if (cfg.bearerToken.isNotBlank()) {
            "Configured (stored privately on device)"
        } else {
            "Tap to paste device key"
        }
    }

    private companion object {
        const val REQUEST_CODE_QR_PAIRING = 49374
        val pairingJson = Json { ignoreUnknownKeys = true }
    }
}
