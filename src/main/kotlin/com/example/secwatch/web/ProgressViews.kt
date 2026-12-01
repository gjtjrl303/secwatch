package com.example.secwatch.web

import com.example.secwatch.application.CheckProgress
import com.example.secwatch.application.CheckProgressSnapshot
import com.example.secwatch.application.CheckStage
import com.example.secwatch.application.SiteScanProgress
import com.example.secwatch.application.SiteScanProgressSnapshot
import com.example.secwatch.sitescan.SiteScanRecorder
import com.example.secwatch.sitescan.SiteScanStage
import java.time.Duration
import java.time.Instant
import org.springframework.stereotype.Component

data class StepView(val label: String, val description: String, val state: String, val detail: String?)

data class LiveAlertView(val name: String, val riskLabel: String, val badge: String, val count: Int)

data class LiveView(val pagesOpened: Int, val recentPages: List<String>, val alerts: List<LiveAlertView>)

data class ProgressPanel(val title: String, val note: String?, val steps: List<StepView>, val live: LiveView? = null)

data class CheckStatusView(val running: Boolean, val panels: List<ProgressPanel>)

/** 상세 화면과 상태 API가 같은 단계 목록을 쓰도록 진행 상태를 화면에 보일 모양으로 바꾼다. */
@Component
class ProgressViews(
    private val checkProgress: CheckProgress,
    private val siteScanProgress: SiteScanProgress,
    private val siteScanRecorder: SiteScanRecorder,
) {
    fun of(projectId: Long): CheckStatusView {
        val panels = listOfNotNull(
            checkProgress.current(projectId)?.let(::libraryPanel),
            if (siteScanRecorder.isRunning(projectId)) sitePanel(siteScanProgress.current(projectId)) else null,
        )
        return CheckStatusView(panels.isNotEmpty(), panels)
    }

    private fun libraryPanel(snapshot: CheckProgressSnapshot): ProgressPanel {
        val queued = snapshot.stage == CheckStage.QUEUED
        val current = LIBRARY_STEPS.indexOfFirst { step -> step.stage == snapshot.stage }
        val steps = LIBRARY_STEPS.mapIndexed { index, step ->
            val state = stateOf(index, if (queued) -1 else current)
            val detail = if (step.stage == CheckStage.EXPLAINING && state == CURRENT && snapshot.total > 0) "${snapshot.done}/${snapshot.total}건" else null
            StepView(step.label, step.description, state, detail)
        }
        return ProgressPanel("라이브러리 점검", if (queued) "앞의 점검이 끝나기를 기다리는 중입니다." else null, steps)
    }

    private fun sitePanel(snapshot: SiteScanProgressSnapshot?): ProgressPanel {
        val stage = snapshot?.stage ?: SiteScanStage.PREPARING
        val current = SITE_STEPS.indexOfFirst { step -> step.stage == stage }
        val steps = SITE_STEPS.mapIndexed { index, step ->
            val state = stateOf(index, current)
            val detail = if (step.stage == SiteScanStage.CRAWLING) crawlingDetail(state, snapshot) else null
            StepView(step.label, step.description, state, detail)
        }
        return ProgressPanel("사이트 점검", null, steps, snapshot?.let(::liveOf))
    }

    private fun liveOf(snapshot: SiteScanProgressSnapshot): LiveView? {
        if (snapshot.pagesOpened == 0 && snapshot.alerts.isEmpty()) return null
        val alerts = snapshot.alerts.map { alert -> LiveAlertView(alert.name, alert.risk.label, SITE_RISK_BADGES.getValue(alert.risk), alert.count) }
        return LiveView(snapshot.pagesOpened, snapshot.recentPages, alerts)
    }

    private fun crawlingDetail(state: String, snapshot: SiteScanProgressSnapshot?): String? {
        snapshot?.pagesFound?.let { pages -> return "페이지 ${pages}개 찾음" }
        if (state != CURRENT || snapshot == null) return null
        return "${Duration.between(snapshot.stageStartedAt, Instant.now()).seconds}초째"
    }

    private fun stateOf(index: Int, current: Int) = when {
        current < 0 -> TODO
        index < current -> DONE
        index == current -> CURRENT
        else -> TODO
    }

    private class LibraryStep(val stage: CheckStage, val label: String, val description: String)

    private class SiteStep(val stage: SiteScanStage, val label: String, val description: String)

    private companion object {
        const val DONE = "done"
        const val CURRENT = "current"
        const val TODO = "todo"

        val LIBRARY_STEPS = listOf(
            LibraryStep(CheckStage.FETCHING, "취약점 조회", "의존성마다 OSV에 알려진 취약점이 있는지 찾습니다."),
            LibraryStep(CheckStage.NOTIFYING, "알림 보내기", "새로 찾은 취약점을 디스코드로 알립니다."),
            LibraryStep(CheckStage.EXPLAINING, "쉬운 요약 만들기", "요약이 없는 취약점을 묶어 Gemini로 쉬운 한국어 요약을 만듭니다."),
        )
        val SITE_STEPS = listOf(
            SiteStep(SiteScanStage.PREPARING, "ZAP 준비", "ZAP을 켜고 검사 규칙을 불러옵니다."),
            SiteStep(SiteScanStage.CRAWLING, "사이트 둘러보기", "첫 페이지에서 링크를 따라 같은 사이트의 페이지를 엽니다. 폼은 제출하지 않습니다."),
            SiteStep(SiteScanStage.INSPECTING, "응답 검사하기", "받은 응답에 보안 헤더 누락, 쿠키 설정, 정보 노출 같은 문제가 있는지 봅니다."),
            SiteStep(SiteScanStage.REPORTING, "결과 정리", "찾은 문제를 정리해 저장합니다."),
        )
    }
}
