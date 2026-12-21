package de.scanvault.sync

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import de.scanvault.MainActivity
import de.scanvault.R
import de.scanvault.ScanVaultApp
import de.scanvault.core.sync.NetworkState
import de.scanvault.data.settings.AppSettings
import java.util.concurrent.TimeUnit

/** Liest den aktuellen Netzwerk- und Ladezustand. */
class NetworkMonitor(private val context: Context) {
    fun state(): NetworkState {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        if (caps == null) return NetworkState(connected = false, charging = plugged)
        return NetworkState(
            connected = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
            wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            ethernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
            vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            charging = plugged,
        )
    }

    fun describe(): String {
        val s = state()
        return when {
            !s.connected -> "Offline"
            s.vpn -> "VPN"
            s.wifi -> "WLAN"
            s.ethernet -> "LAN"
            s.cellular -> "Mobile Daten"
            else -> "Verbunden"
        }
    }
}

/**
 * Plant die Synchronisierung über WorkManager. WorkManager speichert Aufträge persistent;
 * sie überleben App-Ende, Prozess-Kill und Neustart des Geräts.
 */
object SyncScheduler {
    private const val UNIQUE_NOW = "sync-now"
    private const val UNIQUE_PERIODIC = "sync-periodic"
    const val KEY_MANUAL = "manual"

    private fun constraints(s: AppSettings) = Constraints.Builder()
        .setRequiredNetworkType(if (s.allowMobile) NetworkType.CONNECTED else NetworkType.UNMETERED)
        .setRequiresCharging(s.requireCharging)
        .build()

    /** Sofortiger Lauf (nach Scan, beim App-Start oder "Jetzt synchronisieren"). */
    fun syncNow(context: Context, s: AppSettings, manual: Boolean) {
        if (s.manualOnly && !manual) return
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInputData(workDataOf(KEY_MANUAL to manual))
            .setConstraints(if (manual) Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build() else constraints(s))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .apply { if (manual) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_NOW, ExistingWorkPolicy.REPLACE, req)
    }

    /**
     * Periodischer Lauf alle 15 min (Minimum von Android). Damit werden ausstehende Dokumente
     * automatisch hochgeladen, sobald das Ziel wieder erreichbar ist – auch ohne App-Start.
     */
    fun schedulePeriodic(context: Context, s: AppSettings) {
        val wm = WorkManager.getInstance(context)
        if (s.manualOnly) { wm.cancelUniqueWork(UNIQUE_PERIODIC); return }
        val req = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints(s))
            .build()
        wm.enqueueUniquePeriodicWork(UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    fun cancelRunning(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_NOW)
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as ScanVaultApp
        val c = app.container
        val manual = inputData.getBoolean(SyncScheduler.KEY_MANUAL, false)
        runCatching { setForeground(foregroundInfo("Synchronisiere Dokumente …", 0f)) }
        // Nur ein Lauf gleichzeitig (sofort + periodisch können sich überschneiden)
        val report = c.syncMutex.withLockOrNull {
            c.syncEngine { title, p -> runCatching { setForeground(foregroundInfo(title, p)) } }.run(manual)
        } ?: return Result.success()
        val s = c.settings.current()
        c.settings.update { it.copy(lastSyncAt = System.currentTimeMillis(), lastSyncResult = report.message) }
        Notifier.report(applicationContext, report, s)
        return Result.success()
    }

    private fun foregroundInfo(text: String, progress: Float): ForegroundInfo {
        Notifier.ensureChannels(applicationContext)
        val n = NotificationCompat.Builder(applicationContext, Notifier.CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle("ScanVault")
            .setContentText(text)
            .setOngoing(true)
            .setProgress(100, (progress * 100).toInt(), progress <= 0f)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(Notifier.ID_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(Notifier.ID_PROGRESS, n)
    }

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo("Synchronisiere Dokumente …", 0f)
}

suspend fun <T> kotlinx.coroutines.sync.Mutex.withLockOrNull(block: suspend () -> T): T? {
    if (!tryLock()) return null
    return try { block() } finally { unlock() }
}

object Notifier {
    const val CH_PROGRESS = "sync_progress"
    const val CH_RESULT = "sync_result"
    const val ID_PROGRESS = 1001
    private const val ID_SUCCESS = 1002
    private const val ID_FAILURE = 1003

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_PROGRESS, "Upload-Fortschritt", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_RESULT, "Synchronisierungsergebnisse", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun canNotify(context: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun report(context: Context, r: SyncReport, s: AppSettings) {
        if (!canNotify(context)) return
        ensureChannels(context)
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_UPLOADS, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val nm = NotificationManagerCompat.from(context)
        try {
            if (s.notifySuccess && r.archived > 0) {
                nm.notify(ID_SUCCESS, NotificationCompat.Builder(context, CH_RESULT)
                    .setSmallIcon(R.drawable.ic_stat_sync)
                    .setContentTitle("${r.archived} Dokument(e) archiviert")
                    .setContentText(r.archivedTitles.take(3).joinToString())
                    .setContentIntent(open).setAutoCancel(true).build())
            }
            if (s.notifyFailure && (r.failed > 0 || r.review > 0) && r.failedTitles.isNotEmpty()) {
                nm.notify(ID_FAILURE, NotificationCompat.Builder(context, CH_RESULT)
                    .setSmallIcon(R.drawable.ic_stat_sync)
                    .setContentTitle("Upload-Probleme: ${r.failed + r.review}")
                    .setContentText(r.failedTitles.take(3).joinToString())
                    .setContentIntent(open).setAutoCancel(true).build())
            }
        } catch (_: SecurityException) { }
    }
}
