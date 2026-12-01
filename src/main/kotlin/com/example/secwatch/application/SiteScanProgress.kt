package com.example.secwatch.application

import com.example.secwatch.sitescan.SiteScanProgressEvent
import com.example.secwatch.sitescan.SiteScanStage
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import org.springframework.stereotype.Component

data class SiteScanProgressSnapshot(val stage: SiteScanStage, val pagesFound: Int?, val stageStartedAt: Instant)

/** 프로젝트마다 사이트 점검이 지금 어느 단계인지 메모리에 적어 둔다. 점검이 끝나면 지운다. */
@Component
class SiteScanProgress {
    private val snapshots = ConcurrentHashMap<Long, SiteScanProgressSnapshot>()

    fun update(projectId: Long, event: SiteScanProgressEvent) {
        snapshots.compute(projectId) { _, previous ->
            val startedAt = if (previous?.stage == event.stage) previous.stageStartedAt else Instant.now()
            SiteScanProgressSnapshot(event.stage, event.pagesFound ?: previous?.pagesFound, startedAt)
        }
    }

    fun clear(projectId: Long) {
        snapshots.remove(projectId)
    }

    fun current(projectId: Long): SiteScanProgressSnapshot? = snapshots[projectId]
}
