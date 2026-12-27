package ru.rutgk

import android.net.Uri
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern

data class MtProxy(
    val server: String,
    val port: Int,
    val secret: String,
    val pingMs: Long = -1
) {
    val isFakeTls: Boolean get() = secret.startsWith("ee", ignoreCase = true)
    fun toTgUri(): String =
        "tg://proxy?server=${Uri.encode(server)}&port=$port&secret=${Uri.encode(secret)}"
}

class ProxyPoolManager {
    private val linkPattern = Pattern.compile(
        "(?:tg://proxy\\?[^\\s\"'<>]+|https?://t\\.me/proxy\\?[^\\s\"'<>]+)",
        Pattern.CASE_INSENSITIVE
    )

    fun fetchFromSources(urls: List<String>, timeoutMs: Int = 6000): List<MtProxy> {
        val unique = LinkedHashMap<String, MtProxy>()
        for (rawUrl in urls) {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) continue
            runCatching {
                val conn = URL(trimmed).openConnection()
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                val text = conn.getInputStream().bufferedReader().use { it.readText() }
                for (proxy in parseProxies(text)) {
                    unique["${proxy.server}:${proxy.port}:${proxy.secret}"] = proxy
                }
            }
        }
        return unique.values.toList()
    }

    fun parseProxies(text: String): List<MtProxy> {
        val result = mutableListOf<MtProxy>()
        val matcher = linkPattern.matcher(text)
        while (matcher.find()) {
            val uri = runCatching { Uri.parse(matcher.group()) }.getOrNull() ?: continue
            val server = uri.getQueryParameter("server")?.trim().orEmpty()
            val port = uri.getQueryParameter("port")?.toIntOrNull() ?: continue
            val secret = uri.getQueryParameter("secret")?.trim().orEmpty()
            if (server.isNotEmpty() && port in 1..65535 && secret.isNotEmpty()) {
                result.add(MtProxy(server, port, secret))
            }
        }
        return result
    }

    fun findWorking(
        proxies: List<MtProxy>,
        perProxyTimeoutMs: Int = 4000,
        maxThreads: Int = 12,
        onProgress: (checked: Int, total: Int, found: Int) -> Unit = { _, _, _ -> }
    ): List<MtProxy> {
        if (proxies.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(maxThreads.coerceIn(2, 24))
        val working = Collections.synchronizedList(mutableListOf<MtProxy>())
        val checked = AtomicInteger(0)
        val total = proxies.size

        try {
            val tasks = proxies.map { proxy ->
                Callable<Unit> {
                    val ping = tcpPing(proxy.server, proxy.port, perProxyTimeoutMs)
                    if (ping >= 0) {
                        working.add(proxy.copy(pingMs = ping))
                    }
                    onProgress(checked.incrementAndGet(), total, working.size)
                }
            }
            pool.invokeAll(tasks, 30, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }

        return working.sortedWith(
            compareByDescending<MtProxy> { it.isFakeTls }.thenBy { it.pingMs }
        )
    }

    private fun tcpPing(host: String, port: Int, timeoutMs: Int): Long {
        val start = System.currentTimeMillis()
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
            }
            System.currentTimeMillis() - start
        } catch (_: Exception) {
            -1L
        }
    }
}
