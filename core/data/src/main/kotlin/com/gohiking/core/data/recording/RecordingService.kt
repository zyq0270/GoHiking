package com.gohiking.core.data.recording

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.gohiking.core.common.coroutine.ApplicationScope
import com.gohiking.core.common.diag.GhDiagnostics
import com.gohiking.core.common.format.Formatters
import com.gohiking.core.resources.R as CoreR
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * 记录前台服务（F-REC-50/51/52）。只管生命周期与通知；状态全部来自 [RecordingSession]。
 * - ServiceCompat.startForeground 必须在 startForegroundService 后 5 秒内调用（DEV §6.1 红线）
 * - 通知「正在记录 · 距离 x.xx km」每 5 秒更新一次（省电，不是每秒）
 * - 通知动作：暂停 / 继续 / 停止（F-REC-52）；停止 = 停止记录并自动保存（M1 切片；
 *   UI 内停止会弹「保存 / 丢弃」对话框，见 F-REC-07）
 * - stopWithTask=false（manifest）：任务划掉后仍记录（F-REC-51）
 */
@AndroidEntryPoint
class RecordingService : Service() {

    @Inject lateinit var session: RecordingSession

    @Inject
    @ApplicationScope
    lateinit var scope: CoroutineScope

    private var collectJob: Job? = null
    private var lastNotifUpdateAtMs = 0L

    override fun onCreate() {
        super.onCreate()
        createChannel()
        // 5 秒红线：先立即进入前台，内容随后由 collector 刷新
        startInForeground(sessionNotification(0.0, paused = false)) // 0 m
        collectJob = scope.launch {
            session.state
                .collect { state ->
                    val active = state as? SessionState.Active
                    if (active == null) {
                        // N-32：onStartCommand 返回 START_STICKY，进程被系统回收后系统会用
                        // **null intent** 重新 onCreate 本服务。新进程里 RecordingSession 是全新的
                        // Idle 态，原实现在这里无条件 stopForeground + stopSelf()——等于「刚被拉起
                        // 就自杀」：通知消失、采集中断，用户看着手机以为还在记录，轨迹静默丢一大段。
                        // 正确做法：Idle 且存在未结束快照（说明是崩溃/回收重启）时，就地恢复继续采；
                        // Finished 态（用户已主动停止、正等保存/丢弃）则绝不能恢复，否则对话框
                        // 与在采状态互相打架。
                        val restored = state is SessionState.Idle && restoreIfPossible()
                        if (!restored) {
                            stopForegroundCompat()
                            stopSelf()
                        }
                        return@collect
                    }
                    val now = System.currentTimeMillis()
                    if (lastNotifUpdateAtMs == 0L || now - lastNotifUpdateAtMs >= NOTIF_UPDATE_INTERVAL_MS) {
                        lastNotifUpdateAtMs = now
                        startInForeground(
                            sessionNotification(
                                // 盲步有规划折线时显示沿路线已走距离（distanceM 在整段 quality=1 时会是 0）
                                if (active.walkType == "BLIND" && active.routeAvailable) {
                                    active.walkedAlongRouteM
                                } else {
                                    active.distanceM
                                },
                                paused = !active.isRecording,
                                isBlind = active.blindContext != null,
                            ),
                        )
                    }
                }
        }
    }

    /** N-32：崩溃/进程回收后的自恢复。返回 true = 已恢复为 Active，服务继续存活。 */
    private suspend fun restoreIfPossible(): Boolean {
        val has = try {
            session.hasRecoverableSession()
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Timber.w(t, "检查可恢复记录失败")
            false
        }
        if (!has) return false
        return try {
            val ok = session.restoreFromSnapshot()
            if (ok) Timber.i("进程重启后已自动恢复未结束的记录") else Timber.w("恢复记录失败，服务退出")
            ok
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Timber.w(t, "恢复记录异常，服务退出")
            false
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> session.pause()
            ACTION_RESUME -> session.resume()
            ACTION_STOP -> scope.launch {
                session.stop()?.let { draft -> session.save(draft) } // 通知栏停止 = 自动保存（M1 切片）
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        collectJob?.cancel()
        super.onDestroy()
    }

    private fun startInForeground(notification: Notification) {
        ServiceCompat.startForeground(
            this,
            NOTIF_ID,
            notification,
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0,
        )
    }

    private fun stopForegroundCompat() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    /**
     * N-55：入参是米；单位由 [Formatters.distanceText] 按「距离单位」设置决定。
     *
     * 盲步（盲步 F-BLIND-17）**不剧透**规则：通知栏只显示**已走距离**，
     * 不显示剩余距离、不显示目标名/坐标 —— 锁屏时通知栏可见，
     * 显示「还剩 120 m」等于半个剧透。
     */
    private fun sessionNotification(distanceM: Double, paused: Boolean, isBlind: Boolean = false): Notification {
        val title = when {
            paused -> getString(CoreR.string.rec_notif_paused)
            isBlind -> getString(CoreR.string.rec_notif_blind)
            else -> getString(CoreR.string.rec_notif_recording)
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            packageManager.getLaunchIntentForPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle(title)
            .setContentText(getString(CoreR.string.rec_notif_distance, Formatters.distanceText(distanceM)))
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (paused) {
            builder.addAction(0, getString(CoreR.string.rec_action_resume), servicePendingIntent(ACTION_RESUME))
        } else {
            builder.addAction(0, getString(CoreR.string.rec_action_pause), servicePendingIntent(ACTION_PAUSE))
        }
        // 通知栏「停止」实际是「停止并自动保存」（onStartCommand 里 stop()+save()），
        // 与 UI「保存 / 丢弃」对话框语义易混淆 → 改用现有「停止并保存」文案，不新增资源键。
        builder.addAction(0, getString(CoreR.string.rec_stop_confirm), servicePendingIntent(ACTION_STOP))
        return builder.build()
    }

    private fun servicePendingIntent(action: String): PendingIntent = PendingIntent.getService(
        this,
        action.hashCode(),
        Intent(this, RecordingService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(CoreR.string.rec_notif_channel),
                NotificationManager.IMPORTANCE_LOW,
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_ID = "recording"
        const val NOTIF_ID = 1001
        const val ACTION_PAUSE = "com.gohiking.action.PAUSE"
        const val ACTION_RESUME = "com.gohiking.action.RESUME"
        const val ACTION_STOP = "com.gohiking.action.STOP"
        private const val NOTIF_UPDATE_INTERVAL_MS = 5_000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, RecordingService::class.java))
        }

        /**
         * 带异常兜底的启动（F-REC-50）：Android 12+ 后台启动前台服务会抛
         * ForegroundServiceStartNotAllowedException（API 31+，IllegalStateException 子类）；
         * 权限缺失 / ROM 限制会抛 SecurityException。捕获后记诊断日志并返回 false，
         * 绝不把「开始记录」流程带崩。原 [start] 保持不变。
         */
        fun startChecked(context: Context): Boolean = try {
            start(context)
            true
        } catch (t: SecurityException) {
            reportStartFailure("SecurityException", t)
            false
        } catch (t: Throwable) {
            // ForegroundServiceStartNotAllowedException 等统一兜底（不直接引用该类，兼容 minSdk 26）
            reportStartFailure(t.javaClass.simpleName, t)
            false
        }

        private fun reportStartFailure(kind: String, t: Throwable) {
            // 优先记 GhDiagnostics（若可用），否则至少 Timber 落日志；两者都包兜底，绝不二次抛异常
            runCatching {
                GhDiagnostics.record("RecordingService", "startChecked failed: $kind ${t.message}")
            }
            Timber.e(t, "前台服务启动失败 kind=%s", kind)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RecordingService::class.java))
        }
    }
}
