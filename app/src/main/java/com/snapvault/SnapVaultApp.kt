package com.snapvault

import android.app.Application
import android.content.Context
import com.snapvault.data.Ledger
import com.snapvault.data.MediaScanner
import com.snapvault.data.SettingsStore
import com.snapvault.work.BackupRunState
import com.snapvault.work.BackupScheduler
import com.snapvault.work.Notifications
import com.snapvault.work.UploadSpeedTracker

class SnapVaultApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Notifications.ensureChannel(this)
        // 앱이 실행될 때마다 백그라운드 트리거를 복원한다.
        BackupScheduler.sync(this, container.settings.load())
    }
}

/**
 * 수동 DI 컨테이너. 의존성이 4개뿐이라 DI 프레임워크를 쓰지 않는다.
 * Worker 와 UI 가 같은 인스턴스를 공유해야 하므로 Application 에 매달아 둔다.
 */
class AppContainer(context: Context) {
    val settings: SettingsStore = SettingsStore(context)
    val ledger: Ledger = Ledger(context)
    val scanner: MediaScanner = MediaScanner(context)
    val uploadSpeed: UploadSpeedTracker = UploadSpeedTracker()
    val runState: BackupRunState = BackupRunState()
}

val Context.container: AppContainer
    get() = (applicationContext as SnapVaultApp).container
