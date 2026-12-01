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
import java.time.Duration

/**
 * 컨테이너 안 ZAP의 API를 부른다.
 * ZAP은 자기 포트로 온 요청도 다른 사이트로 보낼 요청으로 받기 때문에, 그 포트를 프록시로 두고 http://zap/ 으로 부른다.
 */
class ZapApi(port: Int, private val apiKey: String) {
    private val client = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .proxy(ProxySelector.of(InetSocketAddress("127.0.0.1", port)))
        .connectTimeout(TIMEOUT)
        .build()

    /** 응답이 200이 아니면 [IOException]을 던진다. */
    fun get(path: String, params: Map<String, String> = emptyMap()): JsonNode {
        val query = params.entries.joinToString("&") { (name, value) -> "$name=" + URLEncoder.encode(value, Charsets.UTF_8) }
        val request = HttpRequest.newBuilder(URI.create("http://zap/JSON/$path/" + if (query.isEmpty()) "" else "?$query"))
            .header("X-ZAP-API-Key", apiKey)
            .timeout(TIMEOUT)
            .GET()
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() != 200) throw IOException("ZAP API 응답 코드 ${response.statusCode()}")
        return MAPPER.readTree(response.body())
    }

    private companion object {
        val TIMEOUT: Duration = Duration.ofSeconds(10)
        val MAPPER = ObjectMapper()
    }
}
