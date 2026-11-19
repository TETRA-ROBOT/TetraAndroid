package com.hyulimrobot.tetra

/**
 * 저장된 접속 주소 목록의 순서 규칙 (최근에 접속한 주소가 맨 앞). Android 의존이 없어 단위 테스트로 확인한다.
 *
 * 예전에는 SharedPreferences 의 StringSet 에 넣어 순서가 없었고, 읽을 때 글자 순으로 정렬해서
 * 목록이 최근에 쓴 순서와 상관없이 나왔다. 지금은 순서를 지키는 한 줄짜리 문자열로 저장한다.
 */
object RecentIpList {
    private const val SEPARATOR = "\n"

    /** 접속한 주소를 맨 앞으로 옮긴다 (이미 있으면 원래 자리에서 빼고 앞에 넣음) */
    fun moveToFront(addresses: List<String>, address: String): List<String> =
        listOf(address) + addresses.filter { it != address }

    fun remove(addresses: List<String>, address: String): List<String> =
        addresses.filter { it != address }

    fun encode(addresses: List<String>): String = addresses.joinToString(SEPARATOR)

    fun decode(stored: String?): List<String> =
        stored.orEmpty().split(SEPARATOR).filter { it.isNotBlank() }.distinct()

    /**
     * 예전 StringSet 목록을 옮긴다. 예전 목록에는 순서가 없으므로 마지막으로 접속한 주소만 맨 앞에 두고
     * 나머지는 예전 화면과 같은 글자 순으로 잇는다
     */
    fun migrate(legacy: Set<String>, lastConnected: String): List<String> {
        val sorted = legacy.filter { it.isNotBlank() }.sorted()
        return if (lastConnected.isNotBlank() && lastConnected in sorted) moveToFront(sorted, lastConnected) else sorted
    }
}
