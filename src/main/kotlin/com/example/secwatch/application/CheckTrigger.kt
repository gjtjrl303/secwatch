package com.example.secwatch.application

import com.example.secwatch.dependency.DependenciesImported
import java.util.concurrent.Executor
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.core.task.TaskRejectedException
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener

enum class CheckRequest { STARTED, ALREADY_RUNNING, BUSY }

@Component
class CheckTrigger(
    private val checkRunner: CheckRunner,
    private val checkProgress: CheckProgress,
    @Qualifier("checkExecutor") private val checkExecutor: Executor,
) {
    private val log = LoggerFactory.getLogger(CheckTrigger::class.java)

    /** 커밋된 뒤에만 반응해서 새 의존성이 보이는 상태로 점검한다. 대기열이 가득 차면 버리고, 매일 재점검이 따라잡는다. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    fun onDependenciesImported(event: DependenciesImported) {
        enqueue(event.projectId)
    }

    /** 이미 점검 중이거나 기다리는 점검이 있으면 새로 시작하지 않는다. 새 의존성을 가져왔을 때는 이 검사 없이 다시 점검한다. */
    fun requestNow(projectId: Long): CheckRequest {
        if (checkProgress.isActive(projectId)) return CheckRequest.ALREADY_RUNNING
        return if (enqueue(projectId)) CheckRequest.STARTED else CheckRequest.BUSY
    }

    private fun enqueue(projectId: Long): Boolean {
        checkProgress.queue(projectId)
        return try {
            // 기다림을 풀기 전에 점검 중으로 올려서, 그 사이에 진행 상태가 비어 보이지 않게 한다
            checkExecutor.execute { checkProgress.running(projectId) { checkProgress.dequeue(projectId); runSafely(projectId) } }
            true
        } catch (e: TaskRejectedException) {
            checkProgress.dequeue(projectId)
            log.warn("점검 요청이 가득 차 건너뜁니다. 다음 재점검 때 확인합니다. projectId={}", projectId)
            false
        }
    }

    private fun runSafely(projectId: Long) {
        try {
            checkRunner.run(projectId)
        } catch (e: Exception) {
            log.error("점검에 실패했습니다. projectId={}", projectId, e)
        }
    }
}
