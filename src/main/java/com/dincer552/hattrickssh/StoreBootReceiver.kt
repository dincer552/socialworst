package com.dincer552.hattrickssh

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Preserves the persisted FIFO download/install queue across device reboot
 * and Store self-updates, while safely resetting any orphaned installer session
 * that cannot survive a full OS restart.
 */
class StoreBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        val prefs = context.getSharedPreferences(MANUAL_QUEUE_PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(MANUAL_COORDINATOR_SNAPSHOT_KEY, null)
        val coordinator = StoreQueueCoordinator.fromJson(raw)
        val snapBefore = coordinator.snapshot()

        if (snapBefore.activeInstall != null) {
            val active = snapBefore.activeInstall
            if (!isPackageInstallerSessionActive(context, active.sessionId)) {
                coordinator.recoverOrphanedInstall(
                    "Cihaz yeniden başlatıldı; hazır APK kurulum için tekrar bekliyor."
                )
                StoreInstallSessionStore.remove(context, active.sessionId)
            }
        }

        prefs.edit().putString(MANUAL_COORDINATOR_SNAPSHOT_KEY, coordinator.toJson()).apply()

        StoreUpdateTrace.record(
            context,
            stage = "lifecycle",
            status = "boot_queue_restored",
            message = "Queue snapshot preserved after $action",
            extra = mapOf(
                "action" to action,
                "downloadQueueCount" to coordinator.downloadQueue.size,
                "readyQueueCount" to coordinator.readyQueue.size,
                "activeDownloadAppId" to coordinator.activeDownload?.appId,
                "activeInstallAppId" to coordinator.activeInstall?.appId,
                "installQueueActive" to coordinator.installQueueActive
            )
        )
    }

    companion object {
        const val MANUAL_QUEUE_PREFS_NAME = "store_manual_update_queue"
        const val MANUAL_COORDINATOR_SNAPSHOT_KEY = "coordinator_snapshot_json"
    }
}
