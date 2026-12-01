package com.example.secwatch.support

import com.example.secwatch.sitescan.SiteScanProgressEvent
import com.example.secwatch.sitescan.SiteScanTarget
import com.example.secwatch.sitescan.SiteScanner
import java.util.concurrent.CopyOnWriteArrayList

class FakeSiteScanner : SiteScanner {
    val scanned: MutableList<SiteScanTarget> = CopyOnWriteArrayList()
    var result: String = EMPTY_REPORT
    var failure: RuntimeException? = null
    var onScan: (() -> Unit)? = null
    var events: List<SiteScanProgressEvent> = emptyList()

    fun reset() {
        scanned.clear()
        result = EMPTY_REPORT
        failure = null
        onScan = null
        events = emptyList()
    }

    override fun scan(target: SiteScanTarget, onProgress: (SiteScanProgressEvent) -> Unit): String {
        scanned.add(target)
        events.forEach(onProgress)
        onScan?.invoke()
        failure?.let { throw it }
        return result
    }

    companion object {
        const val EMPTY_REPORT = """{"site":[{"@name":"http://localhost:3000","alerts":[]}]}"""
    }
}
