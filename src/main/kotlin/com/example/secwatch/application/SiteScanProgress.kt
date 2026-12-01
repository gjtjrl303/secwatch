package com.example.secwatch.application

import com.example.secwatch.sitescan.SiteRisk
import com.example.secwatch.sitescan.SiteScanLiveEvent
import com.example.secwatch.sitescan.SiteScanProgressEvent
import com.example.secwatch.sitescan.SiteScanStage
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import org.springframework.stereotype.Component

data class SiteScanAlertCount(val name: String, val risk: SiteRisk, val count: Int)

data class SiteScanProgressSnapshot(
    val stage: SiteScanStage,
    val pagesFound: Int?,
    val stageStartedAt: Instant,
    val pagesOpened: Int = 0,
    val recentPages: List<String> = emptyList(),
    val alerts: List<SiteScanAlertCount> = emptyList(),
)

/** 프로젝트마다 사이트 점검이 지금 어느 단계인지, 무엇을 열고 찾았는지 메모리에 적어 둔다. 점검이 끝나면 지운다. */
@Component
class SiteScanProgress {
    private val snapshots = ConcurrentHashMap<Long, SiteScanProgressSnapshot>()

    fun update(projectId: Long, event: SiteScanProgressEvent) {
        snapshots.compute(projectId) { _, previous ->
            val startedAt = if (previous?.stage == event.stage) previous.stageStartedAt else Instant.now()
            (previous ?: empty()).copy(stage = event.stage, pagesFound = event.pagesFound ?: previous?.pagesFound, stageStartedAt = startedAt)
        }
    }

    fun record(projectId: Long, event: SiteScanLiveEvent) {
        snapshots.compute(projectId) { _, previous ->
            val current = previous ?: empty()
            val counts = current.alerts.associate { alert -> (alert.name to alert.risk) to alert.count }.toMutableMap()
            event.newAlerts.forEach { alert -> counts.merge(alert.name to alert.risk, 1, Int::plus) }
            current.copy(
                pagesOpened = current.pagesOpened + event.newPages.size,
                recentPages = (event.newPages.reversed() + current.recentPages).take(RECENT_PAGES),
                alerts = counts.map { (key, count) -> SiteScanAlertCount(key.first, key.second, count) }
                    .sortedWith(compareBy<SiteScanAlertCount> { alert -> alert.risk.ordinal }.thenByDescending { alert -> alert.count }.thenBy { alert -> alert.name }),
            )
        }
    }

    fun clear(projectId: Long) {
        snapshots.remove(projectId)
    }

    fun current(projectId: Long): SiteScanProgressSnapshot? = snapshots[projectId]

    private fun empty() = SiteScanProgressSnapshot(SiteScanStage.PREPARING, null, Instant.now())

    private companion object {
        const val RECENT_PAGES = 5
    }
}
