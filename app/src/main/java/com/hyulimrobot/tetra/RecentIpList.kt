package com.hyulimrobot.tetra

/** 저장된 접속 주소 하나. address 는 "http://192.168.1.10:80" 꼴, name 은 사람이 알아볼 이름 (비어 있을 수 있음) */
data class SavedServer(val address: String, val name: String)

/** 주소를 나눈 것 (프로토콜, IP, 포트) */
data class ServerAddress(val protocol: String, val host: String, val port: Int) {
    override fun toString(): String = "$protocol://$host:$port"
}

/**
 * 저장된 접속 주소 목록 규칙 (최근에 접속한 주소가 맨 앞). Android 의존이 없어 단위 테스트로 확인한다.
 *
 * 저장은 한 줄에 한 주소 "주소<TAB>이름" 이다. 이름에서 탭·줄바꿈은 공백으로 바꿔 넣으므로 줄이 깨지지 않는다.
 * 이름이 생기기 전 판(주소만 한 줄씩)과 그 전의 순서 없는 StringSet 도 읽는다.
 */
object RecentIpList {
    private const val LINE_SEPARATOR = "\n"
    private const val FIELD_SEPARATOR = "\t"
    const val MAX_NAME_LENGTH = 30

    /**
     * 접속한 주소를 맨 앞으로 옮긴다. 이미 있으면 이름(사람이 고쳤을 수 있음)을 그대로 두고,
     * 처음이면 defaultName 으로 이름을 짓는다 (같은 이름이 있으면 뒤에 1, 2… 를 붙임)
     */
    fun moveToFront(servers: List<SavedServer>, address: String, defaultName: String): List<SavedServer> {
        val existing = servers.firstOrNull { it.address == address }
        val others = servers.filter { it.address != address }
        val entry = existing ?: SavedServer(address, uniqueName(cleanName(defaultName), others.map { it.name }))
        return listOf(entry) + others
    }

    fun remove(servers: List<SavedServer>, address: String): List<SavedServer> =
        servers.filter { it.address != address }

    /**
     * 목록의 한 항목을 고친다 (자리는 그대로). 새 주소가 다른 항목과 겹치면 null
     */
    fun update(servers: List<SavedServer>, oldAddress: String, newAddress: String, newName: String): List<SavedServer>? {
        if (servers.any { it.address == newAddress && it.address != oldAddress }) return null
        return servers.map { if (it.address == oldAddress) SavedServer(newAddress, cleanName(newName)) else it }
    }

    /** base 가 없으면 그대로, 있으면 "base 1", "base 2" … 중 처음 비어 있는 것 */
    fun uniqueName(base: String, existingNames: Collection<String>): String {
        if (base.isEmpty() || base !in existingNames) return base
        var n = 1
        while ("$base $n" in existingNames) n++
        return "$base $n"
    }

    /** 저장 형식을 깨지 않게 탭·줄바꿈을 공백으로 바꾸고 앞뒤 공백을 지우며 길이를 자른다 */
    fun cleanName(raw: String): String =
        raw.replace(Regex("[\\t\\r\\n]+"), " ").trim().take(MAX_NAME_LENGTH)

    /** 싱글관제 /info 의 model(m, h, mh…) → "TETRA-M". 모르면 null */
    fun modelDisplayName(model: String?): String? {
        val trimmed = model?.trim().orEmpty()
        return if (trimmed.isEmpty()) null else "TETRA-${trimmed.uppercase()}"
    }

    fun encode(servers: List<SavedServer>): String =
        servers.joinToString(LINE_SEPARATOR) { "${it.address}$FIELD_SEPARATOR${cleanName(it.name)}" }

    fun decode(stored: String?): List<SavedServer> =
        stored.orEmpty().split(LINE_SEPARATOR)
            .filter { it.isNotBlank() }
            .map { line ->
                val address = line.substringBefore(FIELD_SEPARATOR).trim()
                val name = if (line.contains(FIELD_SEPARATOR)) line.substringAfter(FIELD_SEPARATOR) else ""
                SavedServer(address, cleanName(name))
            }
            .filter { it.address.isNotEmpty() }
            .distinctBy { it.address }

    /**
     * 예전 StringSet 목록을 옮긴다. 순서가 없으므로 마지막으로 접속한 주소만 맨 앞에 두고 나머지는 글자 순.
     * 예전 판에는 이름이 없어 비워 둔다 (목록에는 주소가 제목으로 보이고, 사람이 고쳐 넣을 수 있다)
     */
    fun migrate(legacy: Set<String>, lastConnected: String): List<SavedServer> {
        val sorted = legacy.filter { it.isNotBlank() }.sorted()
        val ordered = if (lastConnected.isNotBlank() && lastConnected in sorted) {
            listOf(lastConnected) + sorted.filter { it != lastConnected }
        } else {
            sorted
        }
        return ordered.map { SavedServer(it, "") }
    }

    /** "http://1.2.3.4:80", "https://1.2.3.4", "1.2.3.4:8080" → 나눈 주소. 형식이 틀리면 null */
    fun parseAddress(address: String): ServerAddress? {
        val protocol = if (address.contains("://")) address.substringBefore("://").lowercase() else "http"
        if (protocol != "http" && protocol != "https") return null
        val rest = address.substringAfter("://")
        val host = rest.substringBefore(':')
        val portText = if (rest.contains(':')) rest.substringAfter(':') else ""
        val port = if (portText.isEmpty()) defaultPort(protocol) else portText.toIntOrNull() ?: return null
        if (!isValidIpv4(host) || port !in 1..65535) return null
        return ServerAddress(protocol, host, port)
    }

    fun defaultPort(protocol: String): Int = if (protocol == "https") 443 else 80

    fun isValidIpv4(host: String): Boolean {
        val parts = host.split('.')
        return parts.size == 4 && parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all(Char::isDigit) && part.toInt() in 0..255
        }
    }
}
