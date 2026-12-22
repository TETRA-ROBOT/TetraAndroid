package com.hyulimrobot.tetra.update

/**
 * GitHub 최신 릴리즈 한 건. 안드로이드를 부르지 않는 순수 계산이라 단위 시험(ReleaseInfoTest)으로 확인한다.
 *
 * 최신 릴리즈는 API(api.github.com) 대신 `…/releases/latest` 의 이동 주소(…/releases/tag/v26.12.2)로 알아낸다.
 * API 는 로그인 없이 IP 하나당 한 시간에 60 번까지라, 현장처럼 휴대폰 여러 대가 같은 공유기 뒤에 있으면 막힌다.
 * APK 이름은 .github/workflows/release.yml 이 붙이는 `tetra-<버전>.apk` 와 같아야 한다.
 */
data class ReleaseInfo(val tag: String, val versionName: String, val versionCode: Int, val apkUrl: String) {
    companion object {
        const val REPO_URL = "https://github.com/TETRA-ROBOT/TetraAndroid"
        const val LATEST_URL = "$REPO_URL/releases/latest"

        private val TAG_IN_URL = Regex("""/releases/tag/(v[^/?#]+)$""")
        private val VERSION_TAG = Regex("""^v([0-9]{2})\.(0[1-9]|1[0-2])\.([1-9][0-9]?)$""")

        /**
         * 태그 → versionCode. app/build.gradle 의 tetraVersionFromDescribe 와 같은 규칙 (YY*10000 + MM*100 + N).
         * 형식이 다르면(예전 v1.1.8 등) null.
         */
        fun versionCodeOf(tag: String): Int? {
            val m = VERSION_TAG.matchEntire(tag) ?: return null
            val (yy, mm, n) = m.destructured
            return yy.toInt() * 10000 + mm.toInt() * 100 + n.toInt()
        }

        /** `…/releases/latest` 가 보낸 이동 주소(Location)에서 릴리즈를 만든다. 알아볼 수 없으면 null */
        fun fromLatestRedirect(location: String?): ReleaseInfo? {
            val tag = location?.trim()?.let { TAG_IN_URL.find(it) }?.groupValues?.get(1) ?: return null
            val code = versionCodeOf(tag) ?: return null
            val name = tag.removePrefix("v")
            return ReleaseInfo(tag, name, code, "$REPO_URL/releases/download/$tag/tetra-$name.apk")
        }
    }

    /** 지금 깔린 판보다 새것인지. 개발판은 versionCode 가 마지막 태그 값이라 같은 판으로 본다 */
    fun isNewerThan(installedVersionCode: Long): Boolean = versionCode > installedVersionCode
}
