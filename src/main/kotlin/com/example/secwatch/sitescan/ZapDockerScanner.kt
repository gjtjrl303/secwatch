package com.example.secwatch.sitescan

import com.example.secwatch.project.SiteCredentials
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.node.TextNode
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.web.util.HtmlUtils

/** Docker로 ZAP을 켜 두고 API로 점검 계획을 실행한다. 공격 요청을 보내지 않고 POST 폼도 제출하지 않는다. */
@Component
class ZapDockerScanner(
    @Value("\${secwatch.site-scan.docker-command:docker}") private val dockerCommand: String,
    @Value("\${secwatch.site-scan.zap-image:ghcr.io/zaproxy/zaproxy:stable}") private val zapImage: String,
    @Value("\${secwatch.site-scan.spider-minutes:1}") private val spiderMinutes: Int,
    @Value("\${secwatch.site-scan.timeout:5m}") private val timeout: Duration,
    @Value("\${secwatch.site-scan.poll-interval:1s}") private val pollInterval: Duration = Duration.ofSeconds(1),
    @Value("\${secwatch.site-scan.live-interval:3s}") private val liveInterval: Duration = Duration.ofSeconds(3),
) : SiteScanner {
    private val log = LoggerFactory.getLogger(ZapDockerScanner::class.java)

    override fun scan(
        target: SiteScanTarget,
        onProgress: (SiteScanProgressEvent) -> Unit,
        onLive: (SiteScanLiveEvent) -> Unit,
    ): String {
        val deadline = System.nanoTime() + timeout.toNanos()
        val targetUrl = target.url
        val localHost = localHostOf(targetUrl)
        // 컨테이너 안에서 localhost는 컨테이너 자신이라서, 이 컴퓨터를 가리키는 이름으로 바꿔 넘긴다
        val containerUrl = if (localHost == null) targetUrl else targetUrl.replaceFirst("://$localHost", "://$HOST_FROM_CONTAINER")
        val secrets = secretsOf(target.credentials)
        fun restoreHost(text: String) = if (localHost == null) text else text.replace(CONTAINER_HOST_IN_URL) { match -> match.groupValues[1] + localHost }
        val containerName = "secwatch-zap-" + UUID.randomUUID().toString().take(8)
        // 바깥 폴더는 이 계정만 들어올 수 있다. 그 안의 폴더만 컨테이너의 다른 사용자가 쓸 수 있게 연다.
        val privateDir = Files.createTempDirectory("secwatch-zap")
        var containerRequested = false
        var interrupted = false
        try {
            val workDir = Files.createDirectory(privateDir.resolve("wrk"))
            Files.setPosixFilePermissions(workDir, PosixFilePermissions.fromString("rwxrwxrwx"))
            Files.writeString(workDir.resolve(PLAN_FILE), plan(containerUrl, target.credentials))
            val apiKey = UUID.randomUUID().toString()
            Files.writeString(workDir.resolve(CONFIG_FILE), config(apiKey))

            val progress = ZapProgressReader(onProgress)
            containerRequested = true
            startContainer(containerName, workDir, privateDir.resolve("docker.log"), deadline)
            val api = ZapApi(portOf(containerName, deadline), apiKey, deadline)
            awaitReady(api, deadline)
            val live = ZapLiveReader(api, originOf(containerUrl), { text -> restoreHost(masked(text, secrets)) }, onLive)
            runPlan(api, progress, live, secrets, deadline)

            val report = workDir.resolve(REPORT_FILE)
            if (!Files.isRegularFile(report)) throw SiteScanFailedException("ZAP이 결과 파일을 만들지 않았습니다.")
            val rawJson = Files.readString(report)
            val maskedJson = target.credentials?.let { credentials -> maskCredentials(rawJson, credentials) } ?: rawJson
            return restoreHost(maskedJson)
        } catch (e: InterruptedException) {
            interrupted = true
            throw SiteScanFailedException("점검이 중단됐습니다.")
        } finally {
            if (containerRequested) removeContainer(containerName)
            deleteWithoutFollowingLinks(privateDir)
            // 컨테이너를 지운 뒤에 중단 표시를 되돌린다. 먼저 되돌리면 지우는 명령을 기다리지 못한다.
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    /** API 키는 명령줄에 나오지 않게 설정 파일로 넘긴다. 요청은 Docker 네트워크를 거쳐 들어와서 보내는 주소는 묻지 않는다. */
    private fun config(apiKey: String) = "api.key=$apiKey\napi.addrs.addr.name=.*\napi.addrs.addr.regex=true\n"

    /**
     * ZAP의 기본 점검 스크립트(zap-baseline.py)와 같은 순서와 같은 규칙이지만 두 가지가 다르다.
     * 스크립트는 페이지의 POST 폼을 제출하고, 시작할 때마다 설치된 규칙 전체를 갱신한다.
     */
    private fun plan(startUrl: String, credentials: SiteCredentials?): String {
        val origin = originOf(startUrl)
        return """
            |env:
            |  contexts:
            |  - name: secwatch
            |    urls:
            |    - ${quoted(origin)}
            |  parameters:
            |    failOnError: true
            |jobs:
            |${credentials?.let { basicAuthJob(origin, it) }.orEmpty()}- type: passiveScan-config
            |  parameters:
            |    enableTags: false
            |    maxAlertsPerRule: 10
            |${if (credentials != null) CAPTURED_CREDENTIALS_RULE_OFF else ""}- type: spider
            |  parameters:
            |    url: ${quoted(startUrl)}
            |    maxDuration: $spiderMinutes
            |    postForm: false
            |- type: passiveScan-wait
            |  parameters:
            |    maxDuration: 0
            |- type: report
            |  parameters:
            |    template: traditional-json
            |    reportDir: /zap/wrk/
            |    reportFile: $REPORT_FILE
        """.trimMargin() + "\n"
    }

    /** 이 사이트로 가는 요청에만 Authorization 헤더를 붙인다. 다른 사이트로 가는 요청에는 붙이지 않는다. */
    private fun basicAuthJob(origin: String, credentials: SiteCredentials): String {
        val token = Base64.getEncoder().encodeToString("${credentials.username}:${credentials.password}".toByteArray(Charsets.UTF_8))
        return listOf(
            "- type: replacer",
            "  parameters:",
            "    deleteAllRules: true",
            "  rules:",
            "  - description: basic-auth",
            "    url: ${quoted("\\Q$origin\\E(?:[/?#].*)?")}",
            "    matchType: req_header",
            "    matchString: Authorization",
            "    matchRegex: false",
            "    replacementString: ${quoted("Basic $token")}",
        ).joinToString("\n", postfix = "\n")
    }

    /** 결과를 DB에 저장하기 전에, 어느 규칙이 요청 내용을 옮겨 적었더라도 인증 정보가 남지 않게 값마다 가린다. */
    private fun maskCredentials(rawJson: String, credentials: SiteCredentials): String {
        val secrets = secretsOf(credentials)
        val root = try {
            REPORT_MAPPER.readTree(rawJson)
        } catch (e: JsonProcessingException) {
            throw SiteScanFailedException("ZAP 결과를 읽지 못했습니다.", e)
        }
        maskTextValues(root, secrets)
        return REPORT_MAPPER.writeValueAsString(root)
    }

    private fun secretsOf(credentials: SiteCredentials?): List<String> {
        if (credentials == null) return emptyList()
        val token = Base64.getEncoder().encodeToString("${credentials.username}:${credentials.password}".toByteArray(Charsets.UTF_8))
        return listOf(token, "${credentials.username}:${credentials.password}", HtmlUtils.htmlEscape(credentials.password), credentials.password)
            .distinct().sortedByDescending { secret -> secret.length }
    }

    private fun masked(text: String, secrets: List<String>) = secrets.fold(text) { current, secret -> current.replace(secret, MASK) }

    private fun maskTextValues(node: JsonNode, secrets: List<String>) {
        fun masked(text: String) = masked(text, secrets)
        when (node) {
            is ObjectNode -> node.fieldNames().asSequence().toList().forEach { name ->
                val child = node.get(name)
                if (name in ZAP_DEFINED_FIELDS) return@forEach
                if (child.isTextual) node.put(name, masked(child.asText())) else maskTextValues(child, secrets)
            }
            is ArrayNode -> (0 until node.size()).forEach { index ->
                val child = node.get(index)
                if (child.isTextual) node.set(index, TextNode(masked(child.asText()))) else maskTextValues(child, secrets)
            }
        }
    }

    private fun originOf(url: String): String {
        val scheme = url.substringBefore("://")
        val authority = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
        return "$scheme://$authority"
    }

    private fun quoted(value: String) = "'" + value.replace("'", "''") + "'"

    /** API 포트는 이 컴퓨터 안에서만 연다. 바깥 포트 번호는 Docker가 비어 있는 것으로 고른다. */
    private fun startContainer(containerName: String, workDir: Path, logFile: Path, deadline: Long) {
        val command = listOf(
            dockerCommand, "run", "-d", "--rm", "--name", containerName,
            "--add-host=$HOST_FROM_CONTAINER:host-gateway",
            "-p", "127.0.0.1::$ZAP_PORT",
            "-v", "$workDir:/zap/wrk:rw",
            zapImage, "zap.sh", "-daemon", "-host", "0.0.0.0", "-port", "$ZAP_PORT",
            "-addoninstall", BETA_PASSIVE_RULES, "-configfile", "/zap/wrk/$CONFIG_FILE",
        )
        val exitCode = runDocker(command, logFile, deadline)
        if (exitCode == 0) return
        val output = readLines(logFile)
        if (output.any { line -> DOCKER_DOWN in line }) throw SiteScanFailedException("Docker가 켜져 있지 않습니다. Docker를 켠 뒤 다시 점검해 주세요.")
        log.warn("ZAP 컨테이너를 띄우지 못했습니다. 종료 코드={}, 출력={}", exitCode, output.takeLast(5).joinToString(" | "))
        throw SiteScanFailedException("ZAP을 띄우지 못했습니다(종료 코드 $exitCode).")
    }

    private fun portOf(containerName: String, deadline: Long): Int {
        val logFile = Files.createTempFile("secwatch-zap-port", ".txt")
        try {
            val exitCode = runDocker(listOf(dockerCommand, "port", containerName, "$ZAP_PORT"), logFile, deadline)
            val port = readLines(logFile).firstNotNullOfOrNull { line -> LOOPBACK_PORT.find(line)?.groupValues?.get(1)?.toInt() }
            if (exitCode != 0 || port == null) throw SiteScanFailedException("ZAP을 띄우지 못했습니다(포트를 찾지 못함).")
            return port
        } finally {
            Files.deleteIfExists(logFile)
        }
    }

    /** 끝나면 종료 코드를 돌려준다. 제한 시간을 넘기면 명령을 끝내고 실패로 알린다. */
    private fun runDocker(command: List<String>, logFile: Path, deadline: Long): Int {
        val process = try {
            ProcessBuilder(command).redirectErrorStream(true).redirectOutput(logFile.toFile()).start()
        } catch (e: IOException) {
            throw SiteScanFailedException("Docker를 실행하지 못했습니다.", e)
        }
        try {
            if (!process.waitFor(maxOf(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)) {
                throw SiteScanFailedException(TIMED_OUT)
            }
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
        return process.exitValue()
    }

    /** ZAP은 켜지는 데 20초쯤 걸린다. 그동안은 연결이 거절되거나 빈 응답이 온다. */
    private fun awaitReady(api: ZapApi, deadline: Long) {
        while (true) {
            try {
                api.get("core/view/version")
                return
            } catch (e: IOException) {
                pause(deadline)
            }
        }
    }

    private fun runPlan(api: ZapApi, progress: ZapProgressReader, live: ZapLiveReader, secrets: List<String>, deadline: Long) {
        val planId = call(deadline) { api.get("automation/action/runPlan", mapOf("filePath" to "/zap/wrk/$PLAN_FILE")).path("planId").asText() }
        var nextLive = System.nanoTime()
        while (true) {
            val status = call(deadline) { api.get("automation/view/planProgress", mapOf("planId" to planId)) }
            progress.read(status.path("info").map { line -> line.asText() })
            if (status.path("finished").asText().isNotBlank()) {
                val errors = status.path("error").map { line -> line.asText() }
                if (errors.isNotEmpty()) throw SiteScanFailedException(failureMessage(errors, secrets))
                val warnings = status.path("warn").map { line -> line.asText() }
                if (warnings.isNotEmpty()) log.warn("ZAP 점검에 경고가 있습니다. 경고={}", masked(warnings.joinToString(" | "), secrets))
                readLive(live)
                return
            }
            if (System.nanoTime() >= nextLive) {
                readLive(live)
                nextLive = System.nanoTime() + liveInterval.toNanos()
            }
            pause(deadline)
        }
    }

    /** 목록은 보여주기만 하는 값이라, 받지 못해도 점검은 이어 간다. */
    private fun readLive(live: ZapLiveReader) {
        try {
            live.read()
        } catch (e: IOException) {
            log.debug("ZAP에서 점검 중 목록을 받지 못했습니다.", e)
        }
    }

    private fun <T> call(deadline: Long, action: () -> T): T = try {
        action()
    } catch (e: IOException) {
        if (System.nanoTime() >= deadline) throw SiteScanFailedException(TIMED_OUT)
        throw SiteScanFailedException("ZAP과 연결이 끊겼습니다.", e)
    }

    private fun pause(deadline: Long) {
        val left = deadline - System.nanoTime()
        if (left <= 0) throw SiteScanFailedException(TIMED_OUT)
        TimeUnit.NANOSECONDS.sleep(minOf(left, pollInterval.toNanos()))
    }

    private fun readLines(file: Path): List<String> = try {
        Files.readAllLines(file)
    } catch (e: IOException) {
        emptyList()
    }

    /** 아는 원인은 고칠 방법이 보이는 문구로 바꾸고, 모르는 원인은 서버 로그에만 남긴다. */
    private fun failureMessage(failures: List<String>, secrets: List<String>): String {
        val accessFailure = failures.firstOrNull { line -> ACCESS_FAILED in line }
        if (accessFailure != null) {
            return if (UNKNOWN_HOST.any { marker -> marker in accessFailure }) "사이트 주소를 찾지 못했습니다. 도메인이 맞는지 확인해 주세요."
            else "사이트에 접속하지 못했습니다. 사이트가 켜져 있는지 확인해 주세요."
        }
        log.warn("ZAP 점검이 실패했습니다. 실패={}", masked(failures.joinToString(" | "), secrets))
        return "ZAP 점검이 실패했습니다."
    }

    /**
     * ZAP을 켜 둔 채 쓰기 때문에 점검이 끝나도 컨테이너는 스스로 꺼지지 않는다.
     * 지우지 못하면 결과는 그대로 두고, 손으로 지울 수 있게 컨테이너 이름을 남긴다.
     */
    private fun removeContainer(containerName: String) {
        val outputFile = try {
            Files.createTempFile("secwatch-zap-rm", ".txt")
        } catch (e: IOException) {
            null
        }
        try {
            val removal = ProcessBuilder(dockerCommand, "rm", "-f", containerName).redirectErrorStream(true)
                .redirectOutput(outputFile?.toFile()?.let(ProcessBuilder.Redirect::to) ?: ProcessBuilder.Redirect.DISCARD).start()
            val finished = try {
                removal.waitFor(CLEANUP_SECONDS, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            } finally {
                if (removal.isAlive) removal.destroyForcibly()
            }
            val output = outputFile?.let(::readLines).orEmpty()
            when {
                !finished -> log.warn("ZAP 컨테이너를 지우지 못했습니다. 지우는 명령이 {}초 안에 끝나지 않았습니다. 컨테이너={}", CLEANUP_SECONDS, containerName)
                removal.exitValue() == 0 || output.any { line -> NO_SUCH_CONTAINER in line } -> Unit
                else -> log.warn("ZAP 컨테이너를 지우지 못했습니다. 컨테이너={}, 종료 코드={}, 출력={}", containerName, removal.exitValue(), output.takeLast(3).joinToString(" | "))
            }
        } catch (e: IOException) {
            log.warn("ZAP 컨테이너를 지우지 못했습니다. Docker를 실행하지 못했습니다. 컨테이너={}", containerName, e)
        } finally {
            outputFile?.let { file -> Files.deleteIfExists(file) }
        }
    }

    /** 컨테이너가 폴더 안에 링크를 만들 수 있어서, 링크를 따라가지 않고 링크 자체만 지운다. */
    private fun deleteWithoutFollowingLinks(directory: Path) {
        try {
            Files.walkFileTree(directory, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
                    Files.deleteIfExists(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(visited: Path, exception: IOException?): FileVisitResult {
                    Files.deleteIfExists(visited)
                    return FileVisitResult.CONTINUE
                }
            })
        } catch (e: IOException) {
            // 지우지 못한 임시 파일은 운영체제가 정리한다. 점검 결과에는 영향이 없다.
        }
    }

    private fun localHostOf(targetUrl: String): String? =
        targetUrl.substringAfter("://").substringBefore('/').substringBefore(':').takeIf { host -> host in LOCAL_HOSTS }

    private companion object {
        const val HOST_FROM_CONTAINER = "host.docker.internal"
        const val PLAN_FILE = "plan.yaml"
        const val CONFIG_FILE = "zap.conf"
        const val ZAP_PORT = 8080
        const val TIMED_OUT = "점검이 제한 시간 안에 끝나지 않았습니다."
        val LOOPBACK_PORT = Regex("""^127\.0\.0\.1:(\d+)$""")
        const val REPORT_FILE = "report.json"
        const val CLEANUP_SECONDS = 10L
        const val MASK = "******"
        const val ACCESS_FAILED = "failed to access URL"
        const val DOCKER_DOWN = "Cannot connect to the Docker daemon"
        const val NO_SUCH_CONTAINER = "No such container"
        val UNKNOWN_HOST = listOf("Name or service not known", "UnknownHost", "No address associated with hostname")

        // 이 규칙은 Basic 인증 헤더를 보면 아이디와 비밀번호를 풀어서 결과에 적는다. 헤더는 우리가 붙인 것이라 끈다.
        // YAML에서 따옴표 없는 off는 false로 읽혀서 따옴표를 붙인다.
        const val CAPTURED_CREDENTIALS_RULE_OFF = "  rules:\n  - id: 10105\n    threshold: \"off\"\n"
        val REPORT_MAPPER = ObjectMapper()

        // ZAP이 정해 둔 번호라 요청 내용이 들어가지 않는다. 짧은 비밀번호와 겹쳐도 위험도와 규칙 번호가 바뀌지 않게 둔다.
        val ZAP_DEFINED_FIELDS = setOf("pluginid", "alertRef", "riskcode", "confidence", "cweid", "wascid", "sourceid", "count")

        // 기본 점검 스크립트가 함께 쓰는 규칙 묶음이다. 빼면 연습용 사이트에서 10종이던 항목이 3종으로 준다.
        const val BETA_PASSIVE_RULES = "pscanrulesBeta"
        val LOCAL_HOSTS = listOf("localhost", "127.0.0.1")

        // 주소의 호스트 자리만 고른다. ZAP 결과에는 `://`와 JSON이 빗금을 이스케이프한 `:\/\/`가 섞여 있다.
        val CONTAINER_HOST_IN_URL = Regex("""(:(?://|\\/\\/))host\.docker\.internal(?=[:/"\\?#]|$)""")
    }
}
