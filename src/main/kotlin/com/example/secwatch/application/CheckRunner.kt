package com.example.secwatch.application

import com.example.secwatch.finding.CheckService
import com.example.secwatch.notify.NewFindingNotifier
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

@Component
class CheckRunner(
    private val checkService: CheckService,
    private val newFindingNotifier: NewFindingNotifier,
    private val vulnerabilityExplanation: VulnerabilityExplanation,
    private val checkProgress: CheckProgress,
) {
    private val log = LoggerFactory.getLogger(CheckRunner::class.java)

    /** 점검이 실패하거나 예외를 던져도 알림은 시도한다. 이전에 못 보낸 항목을 다시 보내기 위해서다. */
    fun run(projectId: Long) = checkProgress.running(projectId) {
        checkProgress.stage(projectId, CheckStage.FETCHING)
        try {
            checkService.check(projectId)
        } catch (e: Exception) {
            log.error("점검 중 예외가 났습니다. 알림은 계속 시도합니다. projectId={}", projectId, e)
        }
        checkProgress.stage(projectId, CheckStage.NOTIFYING)
        newFindingNotifier.notifyPending(projectId)
        // 알림을 늦추지 않도록 요약은 알림 뒤에 만든다
        try {
            vulnerabilityExplanation.explainMissing(projectId)
        } catch (e: Exception) {
            log.error("쉬운 요약을 만드는 중 예외가 났습니다. projectId={}", projectId, e)
        }
    }
}
