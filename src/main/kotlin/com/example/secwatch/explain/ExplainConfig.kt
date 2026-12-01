package com.example.secwatch.explain

import java.time.Duration
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.web.client.RestClient

@Configuration
class ExplainConfig {
    /** 키가 없으면 요약을 만들지 않는다. 앱과 점검은 그대로 돈다. */
    @Bean
    fun vulnerabilityExplainer(
        restClientBuilder: RestClient.Builder,
        @Value("\${secwatch.explain.gemini-api-key:}") apiKey: String,
        @Value("\${secwatch.explain.model:gemini-3.5-flash-lite}") model: String,
        @Value("\${secwatch.explain.base-url:https://generativelanguage.googleapis.com}") baseUrl: String,
    ): VulnerabilityExplainer {
        if (apiKey.isBlank()) return DisabledExplainer
        val requestFactory = SimpleClientHttpRequestFactory().apply {
            setConnectTimeout(Duration.ofSeconds(5))
            setReadTimeout(Duration.ofSeconds(120))
        }
        return GeminiExplainer(restClientBuilder.baseUrl(baseUrl).requestFactory(requestFactory).build(), apiKey.trim(), model)
    }
}
