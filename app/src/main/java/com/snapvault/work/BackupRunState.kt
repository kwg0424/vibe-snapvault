package com.snapvault.work

/** 지금 이 순간 업로드 루프가 돌고 있는지. 홈 화면의 "지금 백업"/"중지" 버튼 전환에 쓴다. */
class BackupRunState {
    @Volatile
    var isRunning: Boolean = false
        private set

    fun start() { isRunning = true }

    fun stop() { isRunning = false }
}
