package com.example.secwatch.sitescan

import com.example.secwatch.project.SiteCredentials

class SiteScanTarget(val url: String, val credentials: SiteCredentials? = null) {
    override fun toString() = "SiteScanTarget(url=$url, credentials=${if (credentials == null) "없음" else "있음"})"
}

enum class SiteScanStage { PREPARING, CRAWLING, INSPECTING, REPORTING }

/** [pagesFound]는 둘러보기가 끝나 찾은 페이지 수를 알게 됐을 때만 채운다. */
data class SiteScanProgressEvent(val stage: SiteScanStage, val pagesFound: Int?)

data class SiteScanLiveAlert(val name: String, val risk: SiteRisk, val url: String)

/** 지난번에 알린 뒤로 새로 연 페이지와 새로 찾은 문제다. */
data class SiteScanLiveEvent(val newPages: List<String>, val newAlerts: List<SiteScanLiveAlert>)

interface SiteScanner {
    /** 주소를 점검하고 도구가 낸 원본 결과를 돌려준다. 점검하지 못하면 [SiteScanFailedException]을 던진다. */
    fun scan(
        target: SiteScanTarget,
        onProgress: (SiteScanProgressEvent) -> Unit = {},
        onLive: (SiteScanLiveEvent) -> Unit = {},
    ): String
}
