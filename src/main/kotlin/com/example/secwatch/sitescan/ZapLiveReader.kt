package com.example.secwatch.sitescan

import com.fasterxml.jackson.databind.JsonNode

/**
 * 점검 중에 ZAP이 연 페이지와 찾은 문제를 물어, 지난번 뒤로 새로 생긴 것만 알린다.
 * ZAP의 알림 목록은 순서를 약속하지 않아서 매번 처음부터 받고 알림 번호로 이미 알린 것을 뺀다.
 */
class ZapLiveReader(
    private val api: ZapApi,
    private val baseUrl: String,
    private val shown: (String) -> String,
    private val onLive: (SiteScanLiveEvent) -> Unit,
) {
    private val seenPages = HashSet<String>()
    private val seenAlerts = HashSet<String>()

    /** 중간에 실패하면 이번에 받은 것은 알리지도 기억하지도 않고, 다음에 다시 받는다. */
    fun read() {
        val pages = api.get("core/view/urls", mapOf("baseurl" to baseUrl)).path("urls")
            .map { url -> url.asText() }.filter { url -> url !in seenPages }.distinct()
        val alerts = allAlerts().filter { alert -> alert.path("id").asText() !in seenAlerts }.distinctBy { alert -> alert.path("id").asText() }

        seenPages += pages
        seenAlerts += alerts.map { alert -> alert.path("id").asText() }
        if (pages.isEmpty() && alerts.isEmpty()) return
        val newAlerts = alerts.map { alert ->
            SiteScanLiveAlert(shown(alert.path("name").asText()), riskOf(alert.path("risk").asText()), shown(alert.path("url").asText()))
        }
        onLive(SiteScanLiveEvent(pages.map(shown), newAlerts))
    }

    /** ZAP의 start는 1부터 센다. 0과 1은 둘 다 첫 알림부터 돌려준다. */
    private fun allAlerts(): List<JsonNode> {
        val alerts = mutableListOf<JsonNode>()
        while (true) {
            val page = api.get("alert/view/alerts", mapOf("baseurl" to baseUrl, "start" to "${alerts.size + 1}", "count" to "$PAGE_SIZE")).path("alerts")
            page.forEach { alert -> alerts.add(alert) }
            if (page.size() < PAGE_SIZE) return alerts
        }
    }

    private fun riskOf(name: String) = SiteRisk.entries.firstOrNull { risk -> risk.name.equals(name, ignoreCase = true) } ?: SiteRisk.INFORMATIONAL

    private companion object {
        const val PAGE_SIZE = 100
    }
}
