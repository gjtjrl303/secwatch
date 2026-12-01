package com.example.secwatch.application

import com.example.secwatch.common.PackageReference
import com.example.secwatch.dependency.Dependency
import com.example.secwatch.dependency.DependencyRepository
import com.example.secwatch.finding.FindingService
import com.example.secwatch.project.Project
import com.example.secwatch.project.ProjectRepository
import com.example.secwatch.support.FakeExternalApiIntegrationTest
import com.example.secwatch.support.osvVulnerability
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

@DisplayName("라이브러리 점검 진행 상태")
class CheckProgressTest : FakeExternalApiIntegrationTest() {
    @Autowired lateinit var checkRunner: CheckRunner
    @Autowired lateinit var checkTrigger: CheckTrigger
    @Autowired lateinit var checkProgress: CheckProgress
    @Autowired lateinit var projectRepository: ProjectRepository
    @Autowired lateinit var dependencyRepository: DependencyRepository
    @Autowired lateinit var findingService: FindingService

    private val ids = listOf("GHSA-1", "GHSA-2", "GHSA-3")
    private var projectId = 0L

    @BeforeEach
    fun seed() {
        val project = Project("a", "a.example.com").apply { changeWebhook("https://discord.com/api/webhooks/1/abc") }
        projectId = projectRepository.save(project).id!!
        dependencyRepository.save(Dependency(project, "npm", "lodash", "4.17.20"))
        fakeVulnerabilitySource.idsByPackageReference = mapOf(PackageReference("npm", "lodash", "4.17.20") to ids)
        fakeVulnerabilitySource.vulnerabilities = ids.associateWith { id -> osvVulnerability(id) }
    }

    @Test
    @DisplayName("점검하는 동안 취약점 조회, 알림, 쉬운 요약 순서로 단계가 바뀌고 끝나면 지운다")
    fun stages_follow_the_run_and_are_cleared() {
        val seen = CopyOnWriteArrayList<CheckProgressSnapshot?>()
        fakeVulnerabilitySource.onFindVulnerabilityIds = { seen.add(checkProgress.current(projectId)) }
        fakeNotifier.onSend = { seen.add(checkProgress.current(projectId)) }
        fakeExplainer.onExplain = { seen.add(checkProgress.current(projectId)) }

        checkRunner.run(projectId)

        assertThat(seen).containsExactly(
            CheckProgressSnapshot(CheckStage.FETCHING, 0, 0),
            CheckProgressSnapshot(CheckStage.NOTIFYING, 0, 0),
            CheckProgressSnapshot(CheckStage.EXPLAINING, 0, 3),
        )
        assertThat(checkProgress.current(projectId)).isNull()
    }

    @Test
    @DisplayName("요약은 묶음을 보낼 때마다 끝낸 건수가 올라간다")
    fun explaining_counts_finished_items() {
        val explanation = VulnerabilityExplanation(findingService, fakeExplainer, 2, checkProgress)
        val seen = CopyOnWriteArrayList<CheckProgressSnapshot?>()
        fakeExplainer.onExplain = { seen.add(checkProgress.current(projectId)) }
        fakeVulnerabilitySource.onFindVulnerabilityIds = null
        checkRunner.run(projectId)
        jdbcTemplate.update("delete from vulnerability_summary")
        seen.clear()

        checkProgress.running(projectId) { explanation.explainMissing(projectId) }

        assertThat(seen).containsExactly(
            CheckProgressSnapshot(CheckStage.EXPLAINING, 0, 3),
            CheckProgressSnapshot(CheckStage.EXPLAINING, 2, 3),
        )
    }

    @Test
    @DisplayName("점검이 실패해도 진행 상태를 지운다")
    fun failure_clears_progress() {
        fakeVulnerabilitySource.failIdLookup = true

        checkRunner.run(projectId)

        assertThat(checkProgress.current(projectId)).isNull()
    }

    @Test
    @DisplayName("지금 점검을 누르면 대기 중이 되고, 점검 중에 다시 누르면 새로 시작하지 않는다")
    fun now_button_does_not_start_twice() {
        val sending = CountDownLatch(1)
        val release = CountDownLatch(1)
        fakeNotifier.onSend = {
            sending.countDown()
            release.await(30, TimeUnit.SECONDS)
        }
        try {
            assertThat(checkTrigger.requestNow(projectId)).isEqualTo(CheckRequest.STARTED)
            assertThat(sending.await(15, TimeUnit.SECONDS)).isTrue()

            assertThat(checkTrigger.requestNow(projectId)).isEqualTo(CheckRequest.ALREADY_RUNNING)
            assertThat(checkProgress.current(projectId)?.stage).isEqualTo(CheckStage.NOTIFYING)
        } finally {
            release.countDown()
        }
        await().atMost(Duration.ofSeconds(15)).until { checkProgress.current(projectId) == null }
        assertThat(fakeNotifier.sent).hasSize(1)
    }

    @Test
    @DisplayName("기다리는 점검은 대기 중으로 보인다")
    fun queued_check_is_waiting() {
        val release = CountDownLatch(1)
        val started = CountDownLatch(2)
        try {
            repeat(2) {
                checkExecutor.execute {
                    started.countDown()
                    release.await(30, TimeUnit.SECONDS)
                }
            }
            assertThat(started.await(10, TimeUnit.SECONDS)).isTrue()

            checkTrigger.requestNow(projectId)

            assertThat(checkProgress.current(projectId)).isEqualTo(CheckProgressSnapshot(CheckStage.QUEUED, 0, 0))
        } finally {
            release.countDown()
        }
        await().atMost(Duration.ofSeconds(15)).until { checkProgress.current(projectId) == null }
    }
}
