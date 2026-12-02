package com.example.secwatch.sitescan

import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 테스트 안에서 ZAP API 흉내를 낸다. 점검 계획 진행은 [steps]를 부를 때마다 하나씩 넘긴다. */
class FakeZapApi(private val workDir: () -> Path) : AutoCloseable {
    data class Step(
        val info: List<String>,
        val finished: Boolean = false,
        val errors: List<String> = emptyList(),
        val warnings: List<String> = emptyList(),
        val urls: List<String>? = null,
        val alerts: List<Map<String, String>>? = null,
    )

    val keys: MutableList<String?> = CopyOnWriteArrayList()
    val paths: MutableList<String> = CopyOnWriteArrayList()
    @Volatile var notReadyTimes = 0
    @Volatile var alertFailures = 0
    @Volatile var stallProgress = false
    @Volatile var finishedServed = false
    @Volatile var writeReport: (Path) -> Unit = { dir -> Files.writeString(dir.resolve("report.json"), """{"target":"${targetOf(dir)}"}""") }
    @Volatile var steps: List<Step> = listOf(Step(ALL_STAGES, finished = true))

    @Volatile private var stepIndex = 0
    @Volatile private var urls: List<String> = emptyList()
    @Volatile private var alerts: List<Map<String, String>> = emptyList()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val handlers = Executors.newCachedThreadPool()
    private val release = CountDownLatch(1)
    val port get() = server.address.port

    init {
        server.createContext("/") { exchange -> exchange.use { handle(it) } }
        server.executor = handlers
        server.start()
    }

    private fun handle(exchange: HttpExchange) {
        keys.add(exchange.requestHeaders.getFirst("X-ZAP-API-Key"))
        val path = exchange.requestURI.path
        paths.add(path + (exchange.requestURI.rawQuery?.let { "?$it" } ?: ""))
        val query = queryOf(exchange.requestURI.rawQuery)
        when (path) {
            "/JSON/core/view/version/" -> {
                if (notReadyTimes > 0) {
                    notReadyTimes--
                    return respond(exchange, 502, "")
                }
                respond(exchange, 200, json(mapOf("version" to "2.17.0")))
            }
            "/JSON/automation/action/runPlan/" -> {
                writeReport(workDir())
                respond(exchange, 200, json(mapOf("planId" to "0")))
            }
            "/JSON/automation/view/planProgress/" -> {
                if (stallProgress) {
                    exchange.sendResponseHeaders(200, 1000)
                    exchange.responseBody.write("{".toByteArray())
                    exchange.responseBody.flush()
                    release.await(30, TimeUnit.SECONDS)
                    return
                }
                val step = steps[minOf(stepIndex, steps.size - 1)]
                stepIndex++
                step.urls?.let { urls = it }
                step.alerts?.let { alerts = it }
                val body = mapOf(
                    "planId" to 0,
                    "started" to "2026-12-01T00:00:00Z",
                    "finished" to if (step.finished) "2026-12-01T00:01:00Z" else "",
                    "info" to step.info,
                    "warn" to step.warnings,
                    "error" to step.errors,
                )
                if (step.finished) finishedServed = true
                respond(exchange, 200, json(body))
            }
            "/JSON/core/view/urls/" -> respond(exchange, 200, json(mapOf("urls" to urls)))
            "/JSON/alert/view/alerts/" -> {
                if (alertFailures > 0) {
                    alertFailures--
                    return respond(exchange, 500, "")
                }
                // ZAP처럼 start는 1부터 센다. 0과 1은 둘 다 첫 알림부터 돌려준다.
                val start = query["start"]?.toInt() ?: 0
                val count = query["count"]?.toInt() ?: alerts.size
                respond(exchange, 200, json(mapOf("alerts" to alerts.drop(maxOf(start - 1, 0)).take(count))))
            }
            else -> respond(exchange, 404, "")
        }
    }

    private fun respond(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray()
        exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) exchange.responseBody.write(bytes)
    }

    private fun queryOf(raw: String?): Map<String, String> = raw.orEmpty().split('&').filter { it.contains('=') }
        .associate { pair -> pair.substringBefore('=') to URLDecoder.decode(pair.substringAfter('='), Charsets.UTF_8) }

    private fun json(value: Any) = MAPPER.writeValueAsString(value)

    override fun close() {
        release.countDown()
        server.stop(0)
        handlers.shutdownNow()
    }

    companion object {
        private val MAPPER = ObjectMapper()

        val ALL_STAGES = listOf(
            "Job passiveScan-config started",
            "Job spider started",
            "Job spider found 4 URLs",
            "Job passiveScan-wait started",
            "Job report started",
            "Job report finished, time taken: 00:00:00",
        )

        fun alert(id: Int, name: String, risk: String, url: String) = mapOf("name" to name, "risk" to risk, "url" to url, "id" to "$id")

        /** 점검 계획에 적힌 마지막 주소(둘러보기 시작 주소)를 읽는다. */
        fun targetOf(dir: Path): String = Files.readAllLines(dir.resolve("plan.yaml")).last { it.contains("url:") }
            .substringAfter("url:").trim().removeSurrounding("'")
    }
}
