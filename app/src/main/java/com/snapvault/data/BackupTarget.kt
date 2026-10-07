package com.snapvault.data

/** 사진을 어디로 보낼지. */
enum class BackupTarget {

    /** WebDAV 서버. 아이디/비밀번호 Basic 인증. */
    WEBDAV,

    /** 자체 API. OIDC(AppAuth) 로 받은 액세스 토큰을 Bearer 로 보낸다. */
    API,
    ;

    companion object {
        fun from(name: String?): BackupTarget =
            entries.firstOrNull { it.name == name } ?: WEBDAV
    }
}
