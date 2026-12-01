package com.example.secwatch.application

import org.springframework.stereotype.Component

enum class CheckStage { QUEUED, FETCHING, NOTIFYING, EXPLAINING }

data class CheckProgressSnapshot(val stage: CheckStage, val done: Int, val total: Int)

/**
 * 프로젝트마다 라이브러리 점검이 어디까지 왔는지 메모리에 적어 둔다.
 * 점검이 앱 안에서 뒤로 도는 작업이라 앱이 재시작되면 점검과 함께 사라져도 된다.
 */
@Component
class CheckProgress {
    private class Entry(var queued: Int = 0, var running: Int = 0, var stage: CheckStage = CheckStage.QUEUED, var done: Int = 0, var total: Int = 0)

    private val entries = HashMap<Long, Entry>()

    @Synchronized
    fun queue(projectId: Long) {
        entries.getOrPut(projectId) { Entry() }.queued++
    }

    @Synchronized
    fun dequeue(projectId: Long) {
        val entry = entries[projectId] ?: return
        entry.queued--
        removeIfIdle(projectId, entry)
    }

    fun <T> running(projectId: Long, block: () -> T): T {
        synchronized(this) { entries.getOrPut(projectId) { Entry() }.running++ }
        try {
            return block()
        } finally {
            synchronized(this) {
                val entry = entries[projectId]
                if (entry != null) {
                    entry.running--
                    removeIfIdle(projectId, entry)
                }
            }
        }
    }

    @Synchronized
    fun stage(projectId: Long, stage: CheckStage) {
        entries[projectId]?.apply {
            this.stage = stage
            done = 0
            total = 0
        }
    }

    @Synchronized
    fun explaining(projectId: Long, done: Int, total: Int) {
        entries[projectId]?.apply {
            stage = CheckStage.EXPLAINING
            this.done = done
            this.total = total
        }
    }

    @Synchronized
    fun isActive(projectId: Long): Boolean = projectId in entries

    @Synchronized
    fun current(projectId: Long): CheckProgressSnapshot? {
        val entry = entries[projectId] ?: return null
        if (entry.running == 0) return CheckProgressSnapshot(CheckStage.QUEUED, 0, 0)
        return CheckProgressSnapshot(entry.stage, entry.done, entry.total)
    }

    private fun removeIfIdle(projectId: Long, entry: Entry) {
        if (entry.queued <= 0 && entry.running <= 0) entries.remove(projectId)
    }
}
