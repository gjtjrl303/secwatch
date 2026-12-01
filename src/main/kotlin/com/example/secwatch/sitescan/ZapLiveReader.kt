package com.example.secwatch.sitescan

/** 점검 중에 ZAP이 연 페이지와 찾은 문제를 물어, 지난번 뒤로 새로 생긴 것만 알린다. */
class ZapLiveReader(
    private val api: ZapApi,
    private val baseUrl: String,
    private val shown: (String) -> String,
    private val onLive: (SiteScanLiveEvent) -> Unit,
) {
    private val seenPages = HashSet<String>()
    private var alertsRead = 0

    fun read() {
        val newPages = api.get("core/view/urls", mapOf("baseurl" to baseUrl)).path("urls")
            .map { url -> url.asText() }.filter { url -> seenPages.add(url) }.map(shown)
        val newAlerts = mutableListOf<SiteScanLiveAlert>()
        while (true) {
            val page = api.get("alert/view/alerts", mapOf("baseurl" to baseUrl, "start" to "$alertsRead", "count" to "$PAGE_SIZE")).path("alerts")
            page.forEach { alert ->
                newAlerts += SiteScanLiveAlert(shown(alert.path("name").asText()), riskOf(alert.path("risk").asText()), shown(alert.path("url").asText()))
            }
            alertsRead += page.size()
            if (page.size() < PAGE_SIZE) break
        }
        if (newPages.isNotEmpty() || newAlerts.isNotEmpty()) onLive(SiteScanLiveEvent(newPages, newAlerts))
    }

    private fun riskOf(name: String) = SiteRisk.entries.firstOrNull { risk -> risk.name.equals(name, ignoreCase = true) } ?: SiteRisk.INFORMATIONAL

    private companion object {
        const val PAGE_SIZE = 100
    }
}
