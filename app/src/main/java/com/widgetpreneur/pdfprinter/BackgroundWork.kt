package com.widgetpreneur.pdfprinter

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Something that takes a while. [message] says what it is. */
internal class LongWork(val message: String, val progress: () -> Progress?, val cancel: () -> Unit)

/**
 * Keeps long work going while people use other apps. Android soon stops an app that nobody sees, unless a notification
 * says what it is doing. The work itself stays where it was started.
 */
class WorkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) works.value.forEach { it.cancel() }
        // Android insists on the notification, even when the work ended before the service was there.
        show(works.value.firstOrNull())
        if (awake == null) {
            // With the screen off the processor would fall asleep in the middle of a page.
            awake = getSystemService<PowerManager>()?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PDFPrinter:work")?.apply { acquire(LONGEST) }
            scope.launch {
                works.collectLatest { open ->
                    val work = open.firstOrNull()
                    if (work == null) stop()
                    else while (true) {
                        delay(1_000)
                        show(work)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun show(work: LongWork?) {
        val notification = NotificationCompat.Builder(this, channel(PROGRESS, "Work in progress", NotificationManager.IMPORTANCE_LOW))
            .setSmallIcon(R.drawable.ic_notification).setContentTitle(work?.message ?: getString(R.string.app_name))
            .setContentIntent(openApp()).setOngoing(true).setOnlyAlertOnce(true).setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "Cancel", PendingIntent.getService(this, 0, Intent(this, WorkService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE))
        val progress = work?.progress?.invoke()
        if (progress == null) notification.setProgress(0, 0, true)
        else notification.setProgress(progress.all, progress.done - 1, false).setContentText(progress.words)
        try {
            ServiceCompat.startForeground(this, PROGRESS_ID, notification.build(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        } catch (failure: IllegalStateException) {
            // The time that Android gives an app for this is used up. The work goes on, but Android may stop it.
            reportFailure("Showing the background work", failure)
            stopSelf()
        }
    }

    private fun stop() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Android gives an app six hours a day for this. After that the work goes on for as long as Android lets it. */
    override fun onTimeout(startId: Int, fgsType: Int) = stop()

    override fun onDestroy() {
        scope.cancel()
        awake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    internal companion object {
        private const val CANCEL = "com.widgetpreneur.pdfprinter.CANCEL_WORK"
        private const val PROGRESS = "progress"
        private const val RESULTS = "results"
        private const val PROGRESS_ID = 1
        private const val RESULT_ID = 2
        private const val LONGEST = 6 * 60 * 60 * 1000L
        private val works = MutableStateFlow<List<LongWork>>(emptyList())

        /** Call this in the moment in which the window leaves the screen. Later Android doesn’t allow it any more. */
        fun begin(context: Context, work: LongWork) {
            works.update { it + work }
            try {
                ContextCompat.startForegroundService(context, Intent(context, WorkService::class.java))
            } catch (failure: IllegalStateException) {
                // The work goes on, but Android may stop it.
                works.update { it - work }
                reportFailure("Starting the background service", failure)
            }
        }

        fun end(work: LongWork) = works.update { it - work }

        /** Tells people who are in another app how the work ended. */
        @SuppressLint("MissingPermission") // Asked for by allowed.
        fun tell(context: Context, title: String, text: String) {
            if (!allowed(context)) return
            NotificationManagerCompat.from(context).notify(RESULT_ID, NotificationCompat.Builder(context, context.channel(RESULTS, "Finished work", NotificationManager.IMPORTANCE_DEFAULT))
                .setSmallIcon(R.drawable.ic_notification).setContentTitle(title).setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(context.openApp()).setAutoCancel(true).build())
        }

        fun forgetResult(context: Context) = NotificationManagerCompat.from(context).cancel(RESULT_ID)

        fun allowed(context: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

        private fun Context.channel(id: String, name: String, importance: Int): String {
            getSystemService<NotificationManager>()?.createNotificationChannel(NotificationChannel(id, name, importance))
            return id
        }

        /** Brings the open window to the front as it is, like a tap on the app’s icon. */
        private fun Context.openApp() = PendingIntent.getActivity(this, 0, packageManager.getLaunchIntentForPackage(packageName), PendingIntent.FLAG_IMMUTABLE)
    }
}
