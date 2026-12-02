package com.example.secwatch.web

import com.example.secwatch.application.CheckProgress
import com.example.secwatch.application.CheckStage
import com.example.secwatch.application.SiteScanProgress
import com.example.secwatch.project.Project
import com.example.secwatch.project.ProjectRepository
import com.example.secwatch.sitescan.SiteRisk
import com.example.secwatch.sitescan.SiteScanLiveAlert
import com.example.secwatch.sitescan.SiteScanLiveEvent
import com.example.secwatch.sitescan.SiteScanProgressEvent
import com.example.secwatch.sitescan.SiteScanRecorder
import com.example.secwatch.sitescan.SiteScanStage
import com.example.secwatch.support.FakeExternalApiIntegrationTest
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.hasSize
import org.hamcrest.Matchers.not
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

@AutoConfigureMockMvc
@DisplayName("점검 진행 상태")
class CheckStatusTest : FakeExternalApiIntegrationTest() {
    @Autowired lateinit var mockMvc: MockMvc
    @Autowired lateinit var projectRepository: ProjectRepository
    @Autowired lateinit var checkProgress: CheckProgress
    @Autowired lateinit var siteScanProgress: SiteScanProgress
    @Autowired lateinit var siteScanRecorder: SiteScanRecorder

    private var projectId = 0L

    @BeforeEach
    fun seed() {
        projectId = projectRepository.save(Project("a", "localhost:3000")).id!!
    }

    @AfterEach
    fun clear() {
        siteScanProgress.clear(projectId)
    }

    @Test
    @DisplayName("점검 중이 아니면 진행 중이 아니라고 돌려준다")
    fun idle() {
        mockMvc.perform(get("/projects/$projectId/check-status"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.running").value(false))
            .andExpect(jsonPath("$.panels", hasSize<Any>(0)))
    }

    @Test
    @DisplayName("라이브러리 점검 중이면 지난 단계, 지금 단계, 남은 단계와 요약 건수를 돌려준다")
    fun library_check_running() {
        checkProgress.running(projectId) {
            checkProgress.explaining(projectId, 40, 136)

            mockMvc.perform(get("/projects/$projectId/check-status"))
                .andExpect(jsonPath("$.running").value(true))
                .andExpect(jsonPath("$.panels[0].title").value("라이브러리 점검"))
                .andExpect(jsonPath("$.panels[0].steps[0].label").value("취약점 조회"))
                .andExpect(jsonPath("$.panels[0].steps[0].state").value("done"))
                .andExpect(jsonPath("$.panels[0].steps[2].label").value("쉬운 요약 만들기"))
                .andExpect(jsonPath("$.panels[0].steps[2].state").value("current"))
                .andExpect(jsonPath("$.panels[0].steps[2].detail").value("40/136건"))
                .andExpect(jsonPath("$.panels[0].steps[2].description").value(containsString("Gemini")))
        }
    }

    @Test
    @DisplayName("기다리는 점검은 대기 중이라고 알리고 모든 단계가 남아 있다")
    fun library_check_queued() {
        checkProgress.queue(projectId)
        try {
            mockMvc.perform(get("/projects/$projectId/check-status"))
                .andExpect(jsonPath("$.running").value(true))
                .andExpect(jsonPath("$.panels[0].note").value("앞의 점검이 끝나기를 기다리는 중입니다."))
                .andExpect(jsonPath("$.panels[0].steps[0].state").value("todo"))
        } finally {
            checkProgress.dequeue(projectId)
        }
    }

    @Test
    @DisplayName("사이트 점검 중이면 지금 단계와 찾은 페이지 수를 돌려준다")
    fun site_scan_running() {
        siteScanRecorder.start(projectId)
        siteScanProgress.update(projectId, SiteScanProgressEvent(SiteScanStage.INSPECTING, 12))

        mockMvc.perform(get("/projects/$projectId/check-status"))
            .andExpect(jsonPath("$.running").value(true))
            .andExpect(jsonPath("$.panels[0].title").value("사이트 점검"))
            .andExpect(jsonPath("$.panels[0].steps[1].label").value("사이트 둘러보기"))
            .andExpect(jsonPath("$.panels[0].steps[1].state").value("done"))
            .andExpect(jsonPath("$.panels[0].steps[1].detail").value("페이지 12개 찾음"))
            .andExpect(jsonPath("$.panels[0].steps[2].label").value("응답 검사하기"))
            .andExpect(jsonPath("$.panels[0].steps[2].state").value("current"))
    }

    @Test
    @DisplayName("사이트 점검 중이면 연 페이지와 찾은 문제 목록을 돌려준다")
    fun site_scan_live_lists() {
        siteScanRecorder.start(projectId)
        siteScanProgress.update(projectId, SiteScanProgressEvent(SiteScanStage.CRAWLING, null))
        siteScanProgress.record(
            projectId,
            SiteScanLiveEvent(
                listOf("http://localhost:3000/", "http://localhost:3000/login"),
                listOf(SiteScanLiveAlert("Cookie No HttpOnly Flag", SiteRisk.LOW, "http://localhost:3000/login")),
            ),
        )

        mockMvc.perform(get("/projects/$projectId/check-status"))
            .andExpect(jsonPath("$.panels[0].live.pagesOpened").value(2))
            .andExpect(jsonPath("$.panels[0].live.recentPages[0]").value("http://localhost:3000/login"))
            .andExpect(jsonPath("$.panels[0].live.alerts[0].name").value("Cookie No HttpOnly Flag"))
            .andExpect(jsonPath("$.panels[0].live.alerts[0].riskLabel").value("낮음"))
            .andExpect(jsonPath("$.panels[0].live.alerts[0].badge").value("sev-low"))
            .andExpect(jsonPath("$.panels[0].live.alerts[0].count").value(1))
    }

    @Test
    @DisplayName("사이트 점검 중이면 상세 화면에도 연 페이지와 찾은 문제 목록이 있다")
    fun detail_shows_site_live_lists() {
        siteScanRecorder.start(projectId)
        siteScanProgress.record(
            projectId,
            SiteScanLiveEvent(listOf("http://localhost:3000/login"), listOf(SiteScanLiveAlert("Cookie No HttpOnly Flag", SiteRisk.LOW, "http://localhost:3000/login"))),
        )

        mockMvc.perform(get("/projects/$projectId"))
            .andExpect(content().string(containsString("연 페이지 1개")))
            .andExpect(content().string(containsString("http://localhost:3000/login")))
            .andExpect(content().string(containsString("Cookie No HttpOnly Flag")))
    }

    @Test
    @DisplayName("아직 받은 목록이 없으면 목록을 보내지 않는다")
    fun no_live_lists_before_anything_is_found() {
        siteScanRecorder.start(projectId)
        siteScanProgress.update(projectId, SiteScanProgressEvent(SiteScanStage.PREPARING, null))

        mockMvc.perform(get("/projects/$projectId/check-status"))
            .andExpect(jsonPath("$.panels[0].live").doesNotExist())
    }

    @Test
    @DisplayName("사이트 점검 기록은 진행 중인데 단계를 모르면 준비 단계로 보여준다")
    fun site_scan_running_without_stage() {
        siteScanRecorder.start(projectId)

        mockMvc.perform(get("/projects/$projectId/check-status"))
            .andExpect(jsonPath("$.panels[0].steps[0].label").value("ZAP 준비"))
            .andExpect(jsonPath("$.panels[0].steps[0].state").value("current"))
    }

    @Test
    @DisplayName("없는 프로젝트는 찾을 수 없다고 알린다")
    fun unknown_project() {
        mockMvc.perform(get("/projects/999999/check-status")).andExpect(status().isNotFound)
    }

    @Test
    @DisplayName("점검 중이면 상세 화면에 진행 상태와 상태를 물어볼 주소가 있고, 지금 점검 버튼을 막는다")
    fun detail_shows_progress_while_running() {
        checkProgress.running(projectId) {
            checkProgress.stage(projectId, CheckStage.FETCHING)

            mockMvc.perform(get("/projects/$projectId"))
                .andExpect(content().string(containsString("data-status-url=\"/projects/$projectId/check-status\"")))
                .andExpect(content().string(containsString("취약점 조회")))
                .andExpect(content().string(containsString("/js/progress.js")))
                .andExpect(content().string(containsString("<button type=\"submit\" disabled")))
        }
    }

    @Test
    @DisplayName("점검 중이 아니면 상세 화면은 상태를 물어보지 않는다")
    fun detail_does_not_poll_when_idle() {
        mockMvc.perform(get("/projects/$projectId"))
            .andExpect(content().string(not(containsString("data-status-url"))))
            .andExpect(content().string(not(containsString("/js/progress.js"))))
    }
}
