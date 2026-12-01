package com.example.secwatch.explain

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.web.client.RestClient

/**
 * 손으로 돌리는 확인용 테스트다. GEMINI_API_KEY를 주지 않으면 건너뛴다.
 * 실제 OSV 원문을 받아 실제 Gemini로 요약하고 결과를 출력한다.
 */
@EnabledIfEnvironmentVariable(named = "GEMINI_API_KEY", matches = ".+")
@DisplayName("실제 Gemini 요약 (직접 실행용)")
class GeminiLiveTest {
    @Test
    @DisplayName("실제 OSV 원문을 보내 한국어 요약을 받는다")
    fun explains_real_advisories() {
        val ids = listOf("GHSA-jfh8-c2jp-5v3q", "GHSA-36p3-wjmg-h94x", "GHSA-q69g-4hcv-6jg4")
        val osv = RestClient.create("https://api.osv.dev")
        val requests = ids.map { id ->
            val node = ObjectMapper().readTree(osv.get().uri("/v1/vulns/{id}", id).retrieve().body(String::class.java))
            ExplainRequest(id, node.path("summary").asText(""), node.path("details").asText(""))
        }
        val explainer = GeminiExplainer(
            RestClient.create("https://generativelanguage.googleapis.com"),
            System.getenv("GEMINI_API_KEY"),
            System.getenv("GEMINI_MODEL") ?: "gemini-3.5-flash-lite",
        )

        val started = System.nanoTime()
        val summaries = explainer.explain(requests)
        println("elapsed ms: ${(System.nanoTime() - started) / 1_000_000}")
        summaries.forEach { (id, summary) -> println("$id (${summary.length}자): $summary") }

        assertThat(summaries).containsOnlyKeys(ids)
    }
}
