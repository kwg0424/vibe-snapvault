package com.snapvault.work

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.snapvault.container

/**
 * 재부팅 / 앱 업데이트 후 예약을 복원한다.
 *
 * 여기서는 큐에 넣기만 한다. Android 15 부터 BOOT_COMPLETED 직후에는
 * dataSync 포그라운드 서비스를 시작할 수 없으므로, 실제 업로드 실행 시점은
 * WorkManager(OS) 판단에 맡긴다.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            -> BackupScheduler.sync(context, context.container.settings.load())
        }
    }
}
