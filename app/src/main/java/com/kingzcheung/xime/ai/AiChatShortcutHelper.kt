package com.kingzcheung.xime.ai

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import com.kingzcheung.xime.R

/**
 * AI 问答快捷入口辅助：
 * 1) 左上角通知中心常驻静音入口（绕过控制中心第三方磁贴过滤）；
 * 2) Android 13+ 主动向系统请求添加控制中心快捷磁贴；
 * 3) 一键拉起带「虚空输入框」和完整输入法的半透明浮窗。
 */
object AiChatShortcutHelper {
    private const val CHANNEL_ID = "cyime_ai_quick_entry"
    private const val NOTIFICATION_ID = 20261221

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun openPopup(context: Context) {
        val intent = Intent(context, AiChatPopupActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        context.startActivity(intent)
    }

    /**
     * 在通知中心挂一条静默常驻快捷入口，点击即呼出虚空输入框与完整输入法。
     * @return true 表示已发送，false 表示缺少通知权限或失败。
     */
    fun showPersistentNotification(context: Context): Boolean {
        if (!hasNotificationPermission(context)) return false
        return try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return false

            val channel = NotificationChannel(
                CHANNEL_ID,
                "AI 问答快捷入口",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "下拉通知栏随时呼出虚空输入框与 AI 问答"
                setShowBadge(false)
                enableVibration(false)
                enableLights(false)
                setSound(null, null)
            }
            nm.createNotificationChannel(channel)

            val openIntent = Intent(context, AiChatPopupActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val pi = PendingIntent.getActivity(
                context,
                NOTIFICATION_ID,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val notification = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_ai_chat_tile)
                .setContentTitle("AI 问答 · 虚空输入框")
                .setContentText("点击随时呼出完整输入法与 AI 问答")
                .setOngoing(true)
                .setAutoCancel(false)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setContentIntent(pi)
                .build()

            nm.notify(NOTIFICATION_ID, notification)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Android 13+ 主动弹出系统对话框请求将「AI 问答」磁贴添加到控制中心。
     */
    fun requestAddQuickSettingsTile(context: Context, onResult: (String) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            onResult("请手动下拉控制中心编辑添加「AI 问答」磁贴")
            return
        }
        try {
            val sbm = context.getSystemService(StatusBarManager::class.java)
            if (sbm == null) {
                onResult("系统不支持 StatusBarManager")
                return
            }
            sbm.requestAddTileService(
                ComponentName(context, AiChatTileService::class.java),
                "AI 问答",
                Icon.createWithResource(context, R.drawable.ic_ai_chat_tile),
                context.mainExecutor,
            ) { resultCode ->
                val msg = when (resultCode) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "已添加到控制中心"
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "控制中心已有此磁贴"
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "未添加（可能被系统拦截或取消，可用通知栏入口）"
                    else -> "系统返回码：$resultCode（如不支持请用通知栏入口）"
                }
                onResult(msg)
            }
        } catch (e: Exception) {
            onResult("请求失败：${e.message ?: e.javaClass.simpleName}")
        }
    }
}
