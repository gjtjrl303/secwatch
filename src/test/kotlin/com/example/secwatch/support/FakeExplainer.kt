package com.example.secwatch.support

import com.example.secwatch.explain.ExplainRequest
import com.example.secwatch.explain.VulnerabilityExplainer
import java.util.concurrent.CopyOnWriteArrayList

class FakeExplainer : VulnerabilityExplainer {
    override var enabled = true
    override val modelName = "fake-model"
    val calls: MutableList<List<ExplainRequest>> = CopyOnWriteArrayList()
    var failWith: RuntimeException? = null

    fun reset() {
        enabled = true
        calls.clear()
        failWith = null
    }

    override fun explain(requests: List<ExplainRequest>): Map<String, String> {
        calls.add(requests)
        failWith?.let { throw it }
        return requests.associate { request -> request.id to "${request.id} 쉬운 요약" }
    }
}
