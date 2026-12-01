package com.example.secwatch.sitescan

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/** ZAP이 단계를 시작하고 끝낼 때 찍는 줄을 읽어, 바뀐 단계만 한 번씩 알린다. */
class ZapProgressReader(private val logFile: Path, private val onProgress: (SiteScanProgressEvent) -> Unit) {
    private var readLines = 0
    private var last: SiteScanProgressEvent? = null

    init {
        report(SiteScanProgressEvent(SiteScanStage.PREPARING, null))
    }

    /** 아직 쓰는 중인 마지막 줄은 [complete]가 아니면 다음에 읽는다. */
    fun read(complete: Boolean) {
        val text = try {
            Files.readString(logFile)
        } catch (e: IOException) {
            return
        }
        val lines = text.split('\n')
        val usable = if (complete) lines else lines.dropLast(1)
        usable.drop(readLines).forEach { line -> eventOf(line)?.let(::report) }
        readLines = maxOf(readLines, usable.size)
    }

    private fun eventOf(line: String): SiteScanProgressEvent? {
        PAGES_FOUND.find(line)?.let { match -> return SiteScanProgressEvent(SiteScanStage.CRAWLING, match.groupValues[1].toInt()) }
        return when {
            "Job spider started" in line -> SiteScanProgressEvent(SiteScanStage.CRAWLING, null)
            "Job passiveScan-wait started" in line -> SiteScanProgressEvent(SiteScanStage.INSPECTING, last?.pagesFound)
            "Job report started" in line -> SiteScanProgressEvent(SiteScanStage.REPORTING, last?.pagesFound)
            else -> null
        }
    }

    private fun report(event: SiteScanProgressEvent) {
        if (event == last) return
        last = event
        onProgress(event)
    }

    private companion object {
        val PAGES_FOUND = Regex("""Job spider found (\d+) URLs""")
    }
}
