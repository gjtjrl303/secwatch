package com.example.secwatch.sitescan

/** 점검 계획의 진행 줄을 읽어, 바뀐 단계만 한 번씩 알린다. */
class ZapProgressReader(private val onProgress: (SiteScanProgressEvent) -> Unit) {
    private var readLines = 0
    private var last: SiteScanProgressEvent? = null

    init {
        report(SiteScanProgressEvent(SiteScanStage.PREPARING, null))
    }

    /** [lines]는 계획을 시작한 뒤 쌓인 진행 줄 전체다. 지난번에 읽은 줄 다음부터 읽는다. */
    fun read(lines: List<String>) {
        lines.drop(readLines).forEach { line -> eventOf(line)?.let(::report) }
        readLines = maxOf(readLines, lines.size)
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
