package com.example.secwatch.sitescan

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ProxySelector
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 컨테이너 안 ZAP의 API를 부른다.
 * ZAP은 자기 포트로 온 요청도 다른 사이트로 보낼 요청으로 받기 때문에, 그 포트를 프록시로 두고 http://zap/ 으로 부른다.
 */
class ZapApi(port: Int, private val apiKey: String, private val deadline: Long) {
    private val client = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .proxy(ProxySelector.of(InetSocketAddress("127.0.0.1", port)))
        .connectTimeout(TIMEOUT)
        .build()

    /** 응답이 200이 아니거나 본문까지 제때 받지 못하면 [IOException]을 던진다. */
    fun get(path: String, params: Map<String, String> = emptyMap()): JsonNode {
        val query = params.entries.joinToString("&") { (name, value) -> "$name=" + URLEncoder.encode(value, Charsets.UTF_8) }
        val request = HttpRequest.newBuilder(URI.create("http://zap/JSON/$path/" + if (query.isEmpty()) "" else "?$query"))
            .header("X-ZAP-API-Key", apiKey)
            .timeout(TIMEOUT)
            .GET()
            .build()
        // 요청의 timeout은 응답 헤더까지만 기다려서, 본문을 받는 시간까지 여기서 묶는다
        val pending = client.sendAsync(request, HttpResponse.BodyHandlers.ofString())
        val response = try {
            pending.get(minOf(TIMEOUT.toNanos(), maxOf(deadline - System.nanoTime(), 1)), TimeUnit.NANOSECONDS)
        } catch (e: TimeoutException) {
            pending.cancel(true)
            throw HttpTimeoutException("ZAP API가 제때 응답하지 않았습니다.")
        } catch (e: InterruptedException) {
            pending.cancel(true)
            throw e
        } catch (e: ExecutionException) {
            throw e.cause as? IOException ?: IOException(e.cause)
        }
        if (response.statusCode() != 200) throw IOException("ZAP API 응답 코드 ${response.statusCode()}")
        return MAPPER.readTree(response.body())
    }

    private companion object {
        val TIMEOUT: Duration = Duration.ofSeconds(10)
        val MAPPER = ObjectMapper()
    }
}
