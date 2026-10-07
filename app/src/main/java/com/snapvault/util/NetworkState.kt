package com.snapvault.util

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * WorkManager 의 UNMETERED 제약이 이미 1차 게이트지만,
 * 작업 큐잉 시점과 실행 시점 사이에 네트워크가 바뀔 수 있고
 * 업로드 중 전환도 잡아내야 하므로 런타임에서 한 번 더 확인한다.
 */
object NetworkState {

    enum class Kind { WIFI_UNMETERED, WIFI_METERED, CELLULAR, OTHER, OFFLINE }

    fun kind(context: Context): Kind {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return Kind.OFFLINE
        val network = cm.activeNetwork ?: return Kind.OFFLINE
        val caps = cm.getNetworkCapabilities(network) ?: return Kind.OFFLINE
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return Kind.OFFLINE

        val unmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ->
                if (unmetered) Kind.WIFI_UNMETERED else Kind.WIFI_METERED
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Kind.CELLULAR
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ->
                if (unmetered) Kind.WIFI_UNMETERED else Kind.OTHER
            else -> Kind.OTHER
        }
    }

    /** 업로드를 허용할 수 있는 상태인가 */
    fun canUpload(context: Context): Boolean = kind(context) == Kind.WIFI_UNMETERED

    fun label(context: Context): String = when (kind(context)) {
        Kind.WIFI_UNMETERED -> "Wi-Fi 연결됨"
        Kind.WIFI_METERED -> "Wi-Fi (종량제)"
        Kind.CELLULAR -> "모바일 데이터"
        Kind.OTHER -> "기타 네트워크"
        Kind.OFFLINE -> "오프라인"
    }

    fun hint(context: Context): String = when (kind(context)) {
        Kind.WIFI_UNMETERED -> "업로드 가능한 상태입니다"
        Kind.WIFI_METERED -> "종량제로 설정된 Wi-Fi 라 백업하지 않습니다"
        Kind.CELLULAR -> "데이터 상태에서는 백업하지 않습니다"
        Kind.OTHER -> "Wi-Fi 가 아니어서 백업하지 않습니다"
        Kind.OFFLINE -> "네트워크에 연결되어 있지 않습니다"
    }
}
