package com.snapvault.util

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

object Permissions {

    /** 라이브러리 전체 읽기 권한이 있는가 (사진·동영상 둘 다 필요) */
    fun hasMediaAccess(context: Context): Boolean =
        mediaPermissions().all { granted(context, it) }

    /**
     * Android 14+ 에서 사용자가 "사진 일부만 선택" 을 고른 상태.
     * 백업 앱은 전체 접근이 필요하므로 UI 에서 안내해야 한다.
     */
    fun hasPartialMediaAccess(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            !granted(context, Manifest.permission.READ_MEDIA_IMAGES) &&
            granted(context, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)

    fun hasNotificationAccess(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            granted(context, Manifest.permission.POST_NOTIFICATIONS)

    /** 앱 시작 시 한 번에 요청할 권한 목록 */
    fun required(): Array<String> = buildList {
        addAll(mediaPermissions())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    /**
     * Android 13+ 는 사진과 동영상 권한이 분리돼 있다.
     * 동영상도 백업 대상이므로 둘 다 받아야 한다 — 하나만 받으면 다른 쪽을 못 읽는다.
     */
    private fun mediaPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
