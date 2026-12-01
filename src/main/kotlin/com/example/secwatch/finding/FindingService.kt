package com.example.secwatch.finding

import com.example.secwatch.common.ErrorCode
import com.example.secwatch.common.SecwatchException
import com.example.secwatch.common.Severity
import com.example.secwatch.project.ProjectRepository
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import java.time.LocalDateTime
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class FindingService(
    private val projectRepository: ProjectRepository,
    private val findingRepository: FindingRepository,
    private val findingStatusHistoryRepository: FindingStatusHistoryRepository,
    private val vulnerabilitySummaryRepository: VulnerabilitySummaryRepository,
) {
    private val objectMapper = ObjectMapper()

    @Transactional(readOnly = true)
    fun list(projectId: Long, status: FindingStatus?, severity: Severity?): List<Finding> {
        if (!projectRepository.existsById(projectId)) throw SecwatchException(ErrorCode.NOT_FOUND_PROJECT)

        val findings = findingRepository.search(projectId, status, severity)
        return findings.sortedWith(compareBy<Finding>({ finding -> finding.severity.ordinal }, { finding -> finding.id }))
    }

    /** 프로젝트 번호별로 열린 항목(새로 발견, 확인함)의 위험도별 개수를 돌려준다. */
    @Transactional(readOnly = true)
    fun openSeverityCounts(): Map<Long, Map<Severity, Long>> =
        findingRepository.countBySeverity(FindingStatus.OPEN)
            .groupBy({ count -> count.projectId }, { count -> count.severity to count.total })
            .mapValues { (_, pairs) -> pairs.toMap() }

    /** 이 프로젝트의 항목 중 쉬운 요약이 아직 없는 취약점을 번호마다 하나씩 돌려준다. */
    @Transactional(readOnly = true)
    fun unexplained(projectId: Long): List<UnexplainedVulnerability> =
        findingRepository.findUnexplained(projectId)
            .distinctBy { finding -> finding.primaryVulnerabilityId }
            .map { finding -> UnexplainedVulnerability(finding.primaryVulnerabilityId, finding.summary, details(finding.rawJson)) }

    @Transactional
    fun saveExplanations(summaries: Map<String, String>, model: String) {
        val now = LocalDateTime.now()
        summaries.forEach { (id, summary) -> vulnerabilitySummaryRepository.insertIfAbsent(id, summary, model, now) }
    }

    @Transactional(readOnly = true)
    fun explanations(vulnerabilityIds: Collection<String>): Map<String, String> =
        if (vulnerabilityIds.isEmpty()) emptyMap()
        else vulnerabilitySummaryRepository.findAllById(vulnerabilityIds.toSet()).associate { saved -> saved.vulnerabilityId to saved.summary }

    private fun details(rawJson: String): String = try {
        objectMapper.readTree(rawJson).path("details").asText("")
    } catch (e: JsonProcessingException) {
        ""
    }

    @Transactional
    fun changeStatus(findingId: Long, newStatus: FindingStatus, projectId: Long? = null): Finding {
        val lockedFinding = findingRepository.findForUpdate(findingId) ?: throw SecwatchException(ErrorCode.NOT_FOUND_FINDING)
        // 프로젝트 번호를 함께 받은 경우에는 그 프로젝트의 항목만 바꿀 수 있다
        if (projectId != null && lockedFinding.project.id != projectId) throw SecwatchException(ErrorCode.NOT_FOUND_FINDING)

        val oldStatus = lockedFinding.status
        if (oldStatus != newStatus) {
            lockedFinding.changeStatus(newStatus)
            findingStatusHistoryRepository.save(FindingStatusHistory(lockedFinding, oldStatus, newStatus, LocalDateTime.now()))
        }
        // 응답에 패키지 정보가 필요해서 의존성과 함께 다시 읽는다
        return findingRepository.findWithDependency(findingId) ?: throw SecwatchException(ErrorCode.NOT_FOUND_FINDING)
    }
}
