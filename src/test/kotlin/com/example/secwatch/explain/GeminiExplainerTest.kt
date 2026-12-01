package com.example.secwatch.explain

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withServerError
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient

@DisplayName("Gemini로 취약점 요약 만들기")
class GeminiExplainerTest {
    private val baseUrl = "https://gemini.test"
    private val key = "test-key-123"
    private lateinit var server: MockRestServiceServer
    private lateinit var explainer: GeminiExplainer

    @BeforeEach
    fun setUp() {
        val builder = RestClient.builder().baseUrl(baseUrl)
        server = MockRestServiceServer.bindTo(builder).build()
        explainer = GeminiExplainer(builder.build(), key, "test-model")
    }

    private fun geminiResponse(text: String, finishReason: String = "STOP") =
        """{"candidates":[{"content":{"parts":[{"text":${com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(text)}}]},"finishReason":"$finishReason"}]}"""

    private val requests = listOf(
        ExplainRequest("GHSA-1", "Prototype pollution", "Details one"),
        ExplainRequest("GHSA-2", "ReDoS", "Details two"),
    )

    @Test
    @DisplayName("키는 주소가 아니라 헤더로 보내고, 취약점 원문을 묶어서 한 번에 보낸다")
    fun sends_key_in_header_and_items_in_one_request() {
        server.expect(requestTo("$baseUrl/v1beta/models/test-model:generateContent"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("x-goog-api-key", key))
            .andExpect(jsonPath("$.systemInstruction.parts[0].text").isNotEmpty)
            .andExpect(jsonPath("$.generationConfig.responseMimeType").value("application/json"))
            .andExpect(jsonPath("$.contents[0].parts[0].text").value(org.hamcrest.Matchers.containsString("GHSA-2")))
            .andRespond(withSuccess(geminiResponse("""[{"id":"GHSA-1","summary":"요약 하나"},{"id":"GHSA-2","summary":"요약 둘"}]"""), MediaType.APPLICATION_JSON))

        val result = explainer.explain(requests)

        assertThat(result).containsExactlyInAnyOrderEntriesOf(mapOf("GHSA-1" to "요약 하나", "GHSA-2" to "요약 둘"))
        server.verify()
    }

    @Test
    @DisplayName("보내지 않은 번호나 빈 요약은 버린다")
    fun drops_unknown_ids_and_blank_summaries() {
        server.expect(requestTo("$baseUrl/v1beta/models/test-model:generateContent"))
            .andRespond(withSuccess(geminiResponse("""[{"id":"GHSA-1","summary":"  "},{"id":"GHSA-9","summary":"엉뚱한 번호"},{"id":"GHSA-2","summary":"요약 둘"}]"""), MediaType.APPLICATION_JSON))

        assertThat(explainer.explain(requests)).containsExactlyEntriesOf(mapOf("GHSA-2" to "요약 둘"))
    }

    @Test
    @DisplayName("너무 긴 요약은 저장 칸에 맞게 버린다")
    fun drops_too_long_summaries() {
        val long = "가".repeat(1001)
        server.expect(requestTo("$baseUrl/v1beta/models/test-model:generateContent"))
            .andRespond(withSuccess(geminiResponse("""[{"id":"GHSA-1","summary":"$long"},{"id":"GHSA-2","summary":"요약 둘"}]"""), MediaType.APPLICATION_JSON))

        assertThat(explainer.explain(requests)).containsOnlyKeys("GHSA-2")
    }

    @Test
    @DisplayName("한도에 걸리면 한도 초과로 알린다")
    fun rate_limit_is_reported_separately() {
        server.expect(requestTo("$baseUrl/v1beta/models/test-model:generateContent"))
            .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS))

        assertThatThrownBy { explainer.explain(requests) }
            .isInstanceOf(ExplainRateLimitedException::class.java)
            .hasMessageNotContaining(key)
    }

    @Test
    @DisplayName("서버 오류나 잘린 응답, JSON이 아닌 응답은 실패로 알리고 키를 오류에 넣지 않는다")
    fun failures_are_reported_without_the_key() {
        server.expect(requestTo("$baseUrl/v1beta/models/test-model:generateContent")).andRespond(withServerError())
        assertThatThrownBy { explainer.explain(requests) }
            .isInstanceOf(ExplainUnavailableException::class.java)
            .hasMessageNotContaining(key)
            .hasStackTraceContaining("500")
        server.reset()

        server.expect(requestTo("$baseUrl/v1beta/models/test-model:generateContent"))
            .andRespond(withSuccess(geminiResponse("""[{"id":"GHSA-1","summ""", "MAX_TOKENS"), MediaType.APPLICATION_JSON))
        assertThatThrownBy { explainer.explain(requests) }.isInstanceOf(ExplainUnavailableException::class.java)
        server.reset()

        server.expect(requestTo("$baseUrl/v1beta/models/test-model:generateContent"))
            .andRespond(withSuccess(geminiResponse("요약을 만들 수 없습니다"), MediaType.APPLICATION_JSON))
        assertThatThrownBy { explainer.explain(requests) }.isInstanceOf(ExplainUnavailableException::class.java)
    }

    @Test
    @DisplayName("보낼 것이 없으면 부르지 않는다")
    fun empty_input_makes_no_call() {
        assertThat(explainer.explain(emptyList())).isEmpty()
        server.verify()
    }
}
