package com.example.secwatch.sitescan

import com.example.secwatch.project.SiteCredentials
import com.example.secwatch.sitescan.FakeZapApi.Companion.ALL_STAGES
import com.example.secwatch.sitescan.FakeZapApi.Companion.alert
import com.example.secwatch.sitescan.FakeZapApi.Step
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension

@DisplayName("Docker로 ZAP 실행")
@ExtendWith(OutputCaptureExtension::class)
class ZapDockerScannerTest {
    @TempDir lateinit var tempDir: Path

    private val calls get() = tempDir.resolve("calls.txt")
    private val planCopy get() = tempDir.resolve("plan-copy.yaml")
    private val configCopy get() = tempDir.resolve("zap-copy.conf")
    private val workDir get() = Path.of(Files.readString(tempDir.resolve("workdir.txt")).trim())

    private val api by lazy { FakeZapApi { workDir } }

    @AfterEach
    fun stopApi() {
        api.close()
    }

    /**
     * docker 대신 부를 스크립트다. 받은 인자를 적어 두고, run이면 점검 계획과 ZAP 설정을 복사해 둔 뒤 [onRun]을 한다.
     * port는 가짜 ZAP API의 포트를 알려주고, rm이면 [onRemove]를 한다. 스크립트 안에서 dir은 마운트한 폴더다.
     */
    private fun fakeDocker(onRun: String, onRemove: String): String {
        val script = tempDir.resolve("docker.sh")
        Files.writeString(
            script,
            listOf(
                "#!/bin/sh",
                "echo \"\$@\" >> \"$calls\"",
                "if [ \"\$1\" = \"rm\" ]; then $onRemove; exit 0; fi",
                "if [ \"\$1\" = \"port\" ]; then echo '127.0.0.1:${api.port}'; exit 0; fi",
                "dir=\"\"",
                "while [ \$# -gt 0 ]; do if [ \"\$1\" = \"-v\" ]; then dir=\"\${2%%:*}\"; fi; shift; done",
                "echo \"\$dir\" > \"${tempDir.resolve("workdir.txt")}\"",
                "ls -ld \"\$(dirname \"\$dir\")\" | cut -c1-10 > \"${tempDir.resolve("parent-mode.txt")}\"",
                "cp \"\$dir/plan.yaml\" \"$planCopy\"",
                "cp \"\$dir/zap.conf\" \"$configCopy\"",
                onRun,
            ).joinToString("\n"),
        )
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"))
        return script.toString()
    }

    private fun scanner(
        onRun: String = "echo container-id; exit 0",
        timeout: Duration = Duration.ofSeconds(10),
        onRemove: String = "exit 0",
    ) = ZapDockerScanner(fakeDocker(onRun, onRemove), "zap-image", 1, timeout, Duration.ofMillis(10), Duration.ofMillis(10))

    private fun messageOf(action: () -> Unit) = assertThrows<SiteScanFailedException> { action() }.message

    private fun target(url: String, credentials: SiteCredentials? = null) = SiteScanTarget(url, credentials)

    private fun apiKeyOf(config: String) = config.lines().first { it.startsWith("api.key=") }.substringAfter("=")

    private val neverFinishes = listOf(Step(listOf("Job spider started")))

    private val credentials = SiteCredentials("user", "topsecret")
    private val basicToken = Base64.getEncoder().encodeToString("user:topsecret".toByteArray())

    @Test
    @DisplayName("둘러보기는 시작 경로에서 시작하고, 점검 범위는 사이트 전체로 둔다")
    fun spider_starts_at_the_path_and_scope_is_the_whole_site() {
        scanner().scan(target("https://dev.example.com/app"))

        val plan = Files.readString(planCopy)
        assertThat(plan).contains("urls:\n    - 'https://dev.example.com'\n")
        assertThat(plan).contains("url: 'https://dev.example.com/app'")
    }

    @Test
    @DisplayName("localhost에 시작 경로가 있으면 호스트만 바꿔 넘긴다")
    fun localhost_with_path_is_translated() {
        scanner().scan(target("http://localhost:3000/app"))

        assertThat(Files.readString(planCopy))
            .contains("- 'http://host.docker.internal:3000'\n")
            .contains("url: 'http://host.docker.internal:3000/app'")
    }

    @Test
    @DisplayName("경로에 작은따옴표가 있어도 점검 계획의 문자열이 깨지지 않는다")
    fun quote_in_path_is_escaped() {
        scanner().scan(target("https://dev.example.com/it's"))

        assertThat(Files.readString(planCopy)).contains("url: 'https://dev.example.com/it''s'")
    }

    @Test
    @DisplayName("인증 정보가 없으면 헤더를 붙이는 작업을 넣지 않는다")
    fun no_credentials_no_replacer() {
        scanner().scan(target("https://dev.example.com"))

        assertThat(Files.readString(planCopy)).doesNotContain("replacer").doesNotContain("Authorization")
    }

    @Test
    @DisplayName("인증 정보가 있으면 둘러보기 전에 이 사이트로 가는 요청에만 Basic 인증 헤더를 붙인다")
    fun credentials_add_basic_auth_header_for_this_site_only() {
        scanner().scan(target("https://dev.example.com/app", credentials))

        val plan = Files.readString(planCopy)
        assertThat(plan).contains("type: replacer").contains("matchString: Authorization").contains("replacementString: 'Basic $basicToken'")
        assertThat(plan.indexOf("type: replacer")).isLessThan(plan.indexOf("type: spider"))

        val urlRegex = Regex(Regex("""url: '(\\Q.*)'""").find(plan)!!.groupValues[1])
        assertThat(urlRegex.matches("https://dev.example.com/app")).isTrue()
        assertThat(urlRegex.matches("https://dev.example.com")).isTrue()
        assertThat(urlRegex.matches("https://dev.example.com?x=1")).isTrue()
        assertThat(urlRegex.matches("https://dev.example.com.evil.example.com/")).isFalse()
        assertThat(urlRegex.matches("https://devXexample.com/")).isFalse()
        assertThat(urlRegex.matches("https://cdn.example.com/https://dev.example.com/")).isFalse()
    }

    @Test
    @DisplayName("인증 정보가 있으면 우리가 붙인 Basic 인증 헤더를 문제로 잡는 규칙(10105)을 끈다")
    fun credentials_turn_off_the_captured_credentials_rule() {
        scanner().scan(target("https://dev.example.com", credentials))

        val plan = Files.readString(planCopy)
        assertThat(plan).contains("  rules:\n  - id: 10105\n    threshold: \"off\"\n")
        assertThat(plan.indexOf("id: 10105")).isLessThan(plan.indexOf("type: spider"))
    }

    @Test
    @DisplayName("인증 정보가 없으면 그 규칙을 끄지 않는다")
    fun no_credentials_keep_the_captured_credentials_rule() {
        scanner().scan(target("https://dev.example.com"))

        assertThat(Files.readString(planCopy)).doesNotContain("10105")
    }

    @Test
    @DisplayName("결과에 아이디와 비밀번호, 인증 헤더 값이 남아 있으면 가리고 돌려준다")
    fun credentials_left_in_the_report_are_masked() {
        val password = "p<w>&\"x\\y"
        val token = Base64.getEncoder().encodeToString("user:$password".toByteArray())
        val htmlEscaped = "p&lt;w&gt;&amp;&quot;x\\y"
        fun json(text: String) = text.replace("\\", "\\\\").replace("\"", "\\\"")
        api.writeReport = { dir ->
            Files.writeString(
                dir.resolve("report.json"),
                """{"site":[{"@name":"https://dev.example.com","alerts":[{"name":"n","otherinfo":"<p>revealing username [user] and password [${json(htmlEscaped)}].</p>","instances":[{"uri":"https://dev.example.com/a","evidence":"Authorization: Basic $token","otherinfo":"pair user:${json(password)} raw ${json(password)}"}]}]}]}""",
            )
        }

        val result = scanner().scan(target("https://dev.example.com", SiteCredentials("user", password)))

        assertThat(result).doesNotContain(token).doesNotContain(htmlEscaped).doesNotContain("p<w>").doesNotContain("p\\u003cw")
        val parsed = com.fasterxml.jackson.databind.ObjectMapper().readTree(result)
        val alert = parsed.path("site")[0].path("alerts")[0]
        assertThat(alert.path("name").asText()).isEqualTo("n")
        assertThat(alert.path("otherinfo").asText()).doesNotContain(htmlEscaped).contains("******")
        val instance = alert.path("instances")[0]
        assertThat(instance.path("uri").asText()).isEqualTo("https://dev.example.com/a")
        assertThat(instance.path("evidence").asText()).isEqualTo("Authorization: Basic ******")
        assertThat(instance.path("otherinfo").asText()).doesNotContain(password)
    }

    @Test
    @DisplayName("비밀번호가 위험도나 규칙 번호와 같아도 그 값은 가리지 않는다")
    fun masking_keeps_risk_and_rule_ids() {
        api.writeReport = { dir ->
            Files.writeString(
                dir.resolve("report.json"),
                """{"site":[{"alerts":[{"pluginid":"3","alertRef":"3","riskcode":"3","confidence":"3","cweid":"3","wascid":"3","sourceid":"3","count":"3","otherinfo":"pw 3"}]}]}""",
            )
        }

        val result = scanner().scan(target("https://dev.example.com", SiteCredentials("user", "3")))

        val alert = com.fasterxml.jackson.databind.ObjectMapper().readTree(result).path("site")[0].path("alerts")[0]
        listOf("pluginid", "alertRef", "riskcode", "confidence", "cweid", "wascid", "sourceid", "count").forEach { field ->
            assertThat(alert.path(field).asText()).`as`(field).isEqualTo("3")
        }
        assertThat(alert.path("otherinfo").asText()).isEqualTo("pw ******")
    }

    @Test
    @DisplayName("localhost 점검에서 비밀번호에 컨테이너용 호스트 이름이 들어 있어도 가린다")
    fun masking_runs_before_localhost_is_restored() {
        val password = "http://host.docker.internal:3000/key"
        api.writeReport = { dir ->
            Files.writeString(
                dir.resolve("report.json"),
                """{"site":[{"alerts":[{"otherinfo":"pw $password","instances":[{"uri":"http://host.docker.internal:3000/a"}]}]}]}""",
            )
        }

        val result = scanner().scan(target("http://localhost:3000", SiteCredentials("user", password)))

        assertThat(result).doesNotContain("localhost:3000/key").doesNotContain(password)
        assertThat(result).contains("http://localhost:3000/a")
    }

    @Test
    @DisplayName("인증 정보는 docker 명령줄에 나오지 않는다")
    fun credentials_never_reach_the_command_line() {
        scanner().scan(target("https://dev.example.com", credentials))

        assertThat(Files.readString(calls)).doesNotContain("topsecret").doesNotContain(basicToken)
    }

    @Test
    @DisplayName("인증 정보를 넣은 점검 계획도 점검이 끝나면 지운다")
    fun plan_with_credentials_is_removed() {
        scanner().scan(target("https://dev.example.com", credentials))

        assertThat(Files.exists(workDir.resolve("plan.yaml"))).isFalse()
    }

    @Test
    @DisplayName("ZAP을 API로 조작하도록 켜 두고, 기본 점검 스크립트와 규칙 전체 갱신은 쓰지 않는다")
    fun runs_zap_as_a_daemon() {
        scanner().scan(target("http://localhost:3000"))

        assertThat(Files.readString(calls))
            .contains("run -d --rm --name secwatch-zap-")
            .contains("zap-image zap.sh -daemon -host 0.0.0.0 -port 8080 -addoninstall pscanrulesBeta -configfile /zap/wrk/zap.conf")
            .doesNotContain("-autorun")
            .doesNotContain("zap-baseline.py")
            .doesNotContain("-addonupdate")
        assertThat(Files.readString(planCopy)).contains("type: spider").contains("maxDuration: 1").contains("template: traditional-json")
    }

    @Test
    @DisplayName("API 포트는 이 컴퓨터 안에서만 열고, 열린 포트 번호를 물어 API를 부른다")
    fun api_port_is_bound_to_loopback_only() {
        scanner().scan(target("http://localhost:3000"))

        val lines = Files.readAllLines(calls)
        assertThat(lines.first()).contains(" -p 127.0.0.1::8080 ").doesNotContain("0.0.0.0:")
        assertThat(lines).anyMatch { line -> line.startsWith("port secwatch-zap-") && line.endsWith(" 8080") }
    }

    @Test
    @DisplayName("점검마다 새 API 키를 만들어 설정 파일로 넘기고, 명령줄에는 쓰지 않고, 그 점검의 API 요청마다 그 키를 붙인다")
    fun a_new_api_key_is_used_for_each_scan() {
        scanner().scan(target("http://localhost:3000"))
        val firstKey = apiKeyOf(Files.readString(configCopy))
        val firstRequests = api.keys.toList()
        scanner().scan(target("http://localhost:3000"))
        val secondKey = apiKeyOf(Files.readString(configCopy))
        val secondRequests = api.keys.drop(firstRequests.size)

        assertThat(firstKey).isNotBlank().isNotEqualTo(secondKey)
        assertThat(Files.readString(configCopy)).contains("api.addrs.addr.name=.*").contains("api.addrs.addr.regex=true")
        assertThat(Files.readString(calls)).doesNotContain(firstKey).doesNotContain(secondKey)
        assertThat(firstRequests).isNotEmpty().allMatch { key -> key == firstKey }
        assertThat(secondRequests).isNotEmpty().allMatch { key -> key == secondKey }
    }

    @Test
    @DisplayName("ZAP이 뜰 때까지 기다린 뒤 점검 계획을 실행한다")
    fun waits_for_zap_then_runs_the_plan() {
        api.notReadyTimes = 3

        scanner().scan(target("http://localhost:3000"))

        assertThat(api.paths.count { path -> path.startsWith("/JSON/core/view/version/") }).isEqualTo(4)
        assertThat(api.paths).contains("/JSON/automation/action/runPlan/?filePath=%2Fzap%2Fwrk%2Fplan.yaml")
    }

    @Test
    @DisplayName("점검 계획에서 POST 폼 제출을 끈다")
    fun plan_disables_post_form_submission() {
        scanner().scan(target("http://localhost:3000"))

        assertThat(Files.readString(planCopy)).contains("postForm: false")
    }

    @Test
    @DisplayName("localhost는 컨테이너에서 이 컴퓨터를 가리키는 이름으로 바꿔 넘기고, 결과에서는 다시 localhost로 되돌린다")
    fun localhost_is_translated_for_the_container() {
        val result = scanner().scan(target("http://localhost:3000"))

        assertThat(Files.readString(planCopy)).contains("'http://host.docker.internal:3000'").doesNotContain("localhost")
        assertThat(result).isEqualTo("""{"target":"http://localhost:3000"}""")
    }

    @Test
    @DisplayName("그 밖의 주소는 그대로 넘긴다")
    fun other_hosts_are_passed_as_is() {
        val result = scanner().scan(target("https://dev.example.com"))

        assertThat(Files.readString(planCopy)).contains("'https://dev.example.com'")
        assertThat(result).isEqualTo("""{"target":"https://dev.example.com"}""")
    }

    @Test
    @DisplayName("이름이 localhost로 시작하기만 하는 주소는 바꾸지 않는다")
    fun host_that_only_starts_with_localhost_is_not_translated() {
        val result = scanner().scan(target("https://localhost.example.com"))

        assertThat(Files.readString(planCopy)).contains("'https://localhost.example.com'")
        assertThat(result).isEqualTo("""{"target":"https://localhost.example.com"}""")
    }

    @Test
    @DisplayName("127.0.0.1도 이 컴퓨터를 가리키는 이름으로 바꿔 넘기고 결과에서 되돌린다")
    fun loopback_address_is_translated() {
        val result = scanner().scan(target("http://127.0.0.1:8080"))

        assertThat(Files.readString(planCopy)).contains("'http://host.docker.internal:8080'")
        assertThat(result).isEqualTo("""{"target":"http://127.0.0.1:8080"}""")
    }

    @Test
    @DisplayName("결과에서는 주소의 호스트만 되돌리고, 경로나 다른 호스트에 든 같은 글자는 그대로 둔다")
    fun only_the_host_is_restored_in_the_result() {
        val report = """{"plain":"http://host.docker.internal:3000/host.docker.internal.js","escaped":"http:\/\/host.docker.internal:3000\/x","bare":"http://host.docker.internal","other":"https://host.docker.internal.example.com/"}"""
        api.writeReport = { dir -> Files.writeString(dir.resolve("report.json"), report) }

        val result = scanner().scan(target("http://localhost:3000"))

        assertThat(result).isEqualTo(
            """{"plain":"http://localhost:3000/host.docker.internal.js","escaped":"http:\/\/localhost:3000\/x","bare":"http://localhost","other":"https://host.docker.internal.example.com/"}"""
        )
    }

    @Test
    @DisplayName("점검 계획의 진행 줄을 읽어 준비, 둘러보기, 응답 검사, 결과 정리 순서로 알리고 찾은 페이지 수는 이어서 알린다")
    fun reports_stages_from_the_plan_progress() {
        val events = CopyOnWriteArrayList<SiteScanProgressEvent>()
        api.steps = listOf(
            Step(listOf("Job spider started")),
            Step(listOf("Job spider started", "Job spider found 4 URLs", "Job passiveScan-wait started")),
            Step(ALL_STAGES, finished = true),
        )

        scanner().scan(target("http://localhost:3000"), { event -> events.add(event) })

        assertThat(events).containsExactly(
            SiteScanProgressEvent(SiteScanStage.PREPARING, null),
            SiteScanProgressEvent(SiteScanStage.CRAWLING, null),
            SiteScanProgressEvent(SiteScanStage.CRAWLING, 4),
            SiteScanProgressEvent(SiteScanStage.INSPECTING, 4),
            SiteScanProgressEvent(SiteScanStage.REPORTING, 4),
        )
    }

    @Test
    @DisplayName("점검 중에 새로 연 페이지와 새로 찾은 문제만 이어서 알리고, 주소는 원래 호스트로 되돌린다")
    fun reports_new_pages_and_alerts_while_scanning() {
        val live = CopyOnWriteArrayList<SiteScanLiveEvent>()
        val home = "http://host.docker.internal:3000/"
        val login = "http://host.docker.internal:3000/login"
        val csp = alert(0, "Content Security Policy (CSP) Header Not Set", "Medium", home)
        val cookie = alert(1, "Cookie No HttpOnly Flag", "Low", login)
        api.steps = listOf(
            Step(listOf("Job spider started"), urls = listOf(home), alerts = listOf(csp)),
            Step(listOf("Job spider started"), urls = listOf(home), alerts = listOf(csp)),
            Step(listOf("Job spider started"), urls = listOf(home, login), alerts = listOf(csp, cookie)),
            Step(ALL_STAGES, finished = true),
        )

        var finishedBeforeFirstLive: Boolean? = null
        scanner().scan(target("http://localhost:3000"), onLive = { event ->
            if (finishedBeforeFirstLive == null) finishedBeforeFirstLive = api.finishedServed
            live.add(event)
        })

        assertThat(finishedBeforeFirstLive).isFalse()
        assertThat(live.flatMap { event -> event.newPages }).containsExactly("http://localhost:3000/", "http://localhost:3000/login")
        assertThat(live.flatMap { event -> event.newAlerts }).containsExactly(
            SiteScanLiveAlert("Content Security Policy (CSP) Header Not Set", SiteRisk.MEDIUM, "http://localhost:3000/"),
            SiteScanLiveAlert("Cookie No HttpOnly Flag", SiteRisk.LOW, "http://localhost:3000/login"),
        )
        assertThat(live).allMatch { event -> event.newPages.isNotEmpty() || event.newAlerts.isNotEmpty() }
    }

    @Test
    @DisplayName("문제가 한 번에 받는 수보다 많아도 빠짐없이 한 번씩만 알린다")
    fun many_alerts_are_reported_once_each() {
        val live = CopyOnWriteArrayList<SiteScanLiveEvent>()
        val many = (0 until 150).map { id -> alert(id, "Rule $id", "Low", "http://host.docker.internal:3000/$id") }
        api.steps = listOf(
            Step(listOf("Job spider started"), alerts = many),
            Step(listOf("Job spider started")),
            Step(ALL_STAGES, finished = true),
        )

        scanner().scan(target("http://localhost:3000"), onLive = { event -> live.add(event) })

        assertThat(live.flatMap { event -> event.newAlerts }.map { alert -> alert.name }).containsExactlyElementsOf((0 until 150).map { id -> "Rule $id" })
    }

    @Test
    @DisplayName("목록을 받다가 실패하면 그때 받은 것은 버리고 다음에 다시 받아 한 번씩만 알린다")
    fun failed_live_read_is_retried_without_losing_or_repeating() {
        val live = CopyOnWriteArrayList<SiteScanLiveEvent>()
        val page = "http://host.docker.internal:3000/"
        val csp = alert(0, "CSP", "Medium", page)
        api.alertFailures = 1
        api.steps = listOf(
            Step(listOf("Job spider started"), urls = listOf(page), alerts = listOf(csp)),
            Step(listOf("Job spider started")),
            Step(ALL_STAGES, finished = true),
        )

        scanner().scan(target("http://localhost:3000"), onLive = { event -> live.add(event) })

        assertThat(live.flatMap { event -> event.newPages }).containsExactly("http://localhost:3000/")
        assertThat(live.flatMap { event -> event.newAlerts }).containsExactly(SiteScanLiveAlert("CSP", SiteRisk.MEDIUM, "http://localhost:3000/"))
    }

    @Test
    @DisplayName("목록을 받지 못해도 점검 결과는 돌려준다")
    fun live_failure_does_not_fail_the_scan() {
        api.alertFailures = Int.MAX_VALUE

        val result = scanner().scan(target("http://localhost:3000"))

        assertThat(result).isEqualTo("""{"target":"http://localhost:3000"}""")
    }

    @Test
    @DisplayName("목록을 받지 못해도 점검 계획의 실패 이유를 알려준다")
    fun live_failure_does_not_hide_the_plan_failure() {
        api.alertFailures = Int.MAX_VALUE
        api.steps = listOf(Step(emptyList(), finished = true, errors = listOf("Job spider failed to access URL https://no.example.com : no.example.com: Name or service not known")))

        assertThat(messageOf { scanner().scan(target("https://no.example.com")) })
            .isEqualTo("사이트 주소를 찾지 못했습니다. 도메인이 맞는지 확인해 주세요.")
    }

    @Test
    @DisplayName("점검 중에 받은 페이지 주소와 문제 이름에 인증 정보가 들어 있으면 가린다")
    fun live_updates_are_masked() {
        val live = CopyOnWriteArrayList<SiteScanLiveEvent>()
        api.steps = listOf(
            Step(
                listOf("Job spider started"),
                urls = listOf("https://dev.example.com/?p=topsecret"),
                alerts = listOf(alert(0, "Leak user:topsecret", "High", "https://dev.example.com/$basicToken")),
            ),
            Step(ALL_STAGES, finished = true),
        )

        scanner().scan(target("https://dev.example.com", credentials), onLive = { event -> live.add(event) })

        assertThat(live.toString()).doesNotContain("topsecret").doesNotContain(basicToken).contains("******")
    }

    @Test
    @DisplayName("주소를 찾지 못해 실패하면 도메인을 확인하라고 알려준다")
    fun unknown_host_explains_domain() {
        api.steps = listOf(Step(emptyList(), finished = true, errors = listOf("Job spider failed to access URL https://no.example.com check that it is valid : no.example.com: Name or service not known")))

        assertThat(messageOf { scanner().scan(target("https://no.example.com")) })
            .isEqualTo("사이트 주소를 찾지 못했습니다. 도메인이 맞는지 확인해 주세요.")
    }

    @Test
    @DisplayName("사이트에 접속하지 못해 실패하면 사이트가 켜져 있는지 확인하라고 알려준다")
    fun connection_refused_explains_site_is_down() {
        api.steps = listOf(Step(emptyList(), finished = true, errors = listOf("Job spider failed to access URL http://host.docker.internal:8799 : Connect to http://host.docker.internal:8799 failed: Connection refused")))

        assertThat(messageOf { scanner().scan(target("http://localhost:8799")) })
            .isEqualTo("사이트에 접속하지 못했습니다. 사이트가 켜져 있는지 확인해 주세요.")
    }

    @Test
    @DisplayName("Docker가 꺼져 있어 실패하면 Docker를 켜라고 알려준다")
    fun docker_daemon_down_explains_docker() {
        val onRun = "echo 'docker: Cannot connect to the Docker daemon at unix:///var/run/docker.sock. Is the docker daemon running?.'; exit 125"

        assertThat(messageOf { scanner(onRun).scan(target("http://localhost:3000")) })
            .isEqualTo("Docker가 켜져 있지 않습니다. Docker를 켠 뒤 다시 점검해 주세요.")
    }

    @Test
    @DisplayName("ZAP 컨테이너를 띄우지 못하면 종료 코드를 알려준다")
    fun container_that_does_not_start_fails() {
        assertThat(messageOf { scanner("echo 'no such image'; exit 1").scan(target("http://localhost:3000")) })
            .isEqualTo("ZAP을 띄우지 못했습니다(종료 코드 1).")
    }

    @Test
    @DisplayName("모르는 실패면 실패했다고만 알려주고, 실패 줄은 인증 정보를 가려 서버 로그에 남긴다")
    fun unknown_failure_is_logged_without_credentials(output: CapturedOutput) {
        api.steps = listOf(Step(emptyList(), finished = true, errors = listOf("Job report failed for user:topsecret and $basicToken")))

        assertThat(messageOf { scanner().scan(target("http://localhost:3000", credentials)) })
            .isEqualTo("ZAP 점검이 실패했습니다.")
        assertThat(output.out).contains("Job report failed for").doesNotContain("topsecret").doesNotContain(basicToken)
    }

    @Test
    @DisplayName("경고만 있으면 점검은 성공으로 두고, 경고는 인증 정보를 가려 서버 로그에 남긴다")
    fun warnings_are_logged_and_the_scan_succeeds(output: CapturedOutput) {
        api.steps = listOf(Step(ALL_STAGES, finished = true, warnings = listOf("Job spider warned for user:topsecret")))

        val result = scanner().scan(target("https://dev.example.com", credentials))

        assertThat(result).isEqualTo("""{"target":"https://dev.example.com"}""")
        assertThat(output.out).contains("Job spider warned for").doesNotContain("topsecret")
    }

    @Test
    @DisplayName("ZAP이 응답 본문을 보내다 멈춰도 제한 시간에 끝내고 컨테이너를 지운다")
    fun stalled_response_body_times_out() {
        api.stallProgress = true
        val startedAt = System.nanoTime()

        val message = messageOf { scanner(timeout = Duration.ofSeconds(1)).scan(target("http://localhost:3000")) }

        assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).isLessThan(Duration.ofSeconds(5))
        assertThat(message).isEqualTo("점검이 제한 시간 안에 끝나지 않았습니다.")
        assertThat(Files.readAllLines(calls).last()).startsWith("rm -f secwatch-zap-")
    }

    @Test
    @DisplayName("결과 파일이 없으면 점검 실패다")
    fun missing_report_fails() {
        api.writeReport = {}

        assertThat(messageOf { scanner().scan(target("http://localhost:3000")) }).isEqualTo("ZAP이 결과 파일을 만들지 않았습니다.")
    }

    @Test
    @DisplayName("점검이 끝나면 성공해도 컨테이너를 지운다")
    fun container_is_removed_after_success() {
        scanner().scan(target("http://localhost:3000"))

        assertThat(Files.readAllLines(calls).last()).startsWith("rm -f secwatch-zap-")
    }

    @Test
    @DisplayName("점검 계획이 실패해도 컨테이너를 지운다")
    fun container_is_removed_after_failure() {
        api.steps = listOf(Step(emptyList(), finished = true, errors = listOf("Job spider failed")))

        messageOf { scanner().scan(target("http://localhost:3000")) }

        assertThat(Files.readAllLines(calls).last()).startsWith("rm -f secwatch-zap-")
    }

    @Test
    @DisplayName("제한 시간을 넘기면 컨테이너를 지우고 점검 실패로 끝낸다")
    fun timeout_removes_the_container_and_fails() {
        api.steps = neverFinishes

        val message = messageOf { scanner(timeout = Duration.ofMillis(500)).scan(target("http://localhost:3000")) }

        assertThat(message).isEqualTo("점검이 제한 시간 안에 끝나지 않았습니다.")
        assertThat(Files.readAllLines(calls).last()).startsWith("rm -f secwatch-zap-")
    }

    @Test
    @DisplayName("ZAP이 제한 시간 안에 뜨지 않아도 컨테이너를 지우고 점검 실패로 끝낸다")
    fun zap_that_never_answers_times_out() {
        api.notReadyTimes = Int.MAX_VALUE

        val message = messageOf { scanner(timeout = Duration.ofMillis(500)).scan(target("http://localhost:3000")) }

        assertThat(message).isEqualTo("점검이 제한 시간 안에 끝나지 않았습니다.")
        assertThat(Files.readAllLines(calls).last()).startsWith("rm -f secwatch-zap-")
    }

    @Test
    @DisplayName("컨테이너를 띄우는 명령이 제한 시간 안에 끝나지 않아도 컨테이너를 지운다")
    fun stuck_docker_run_is_cleaned_up() {
        val message = messageOf { scanner("sleep 30", Duration.ofMillis(300)).scan(target("http://localhost:3000")) }

        assertThat(message).isEqualTo("점검이 제한 시간 안에 끝나지 않았습니다.")
        assertThat(Files.readAllLines(calls).last()).startsWith("rm -f secwatch-zap-")
    }

    @Test
    @DisplayName("컨테이너를 지우는 명령이 끝나지 않으면 그 명령도 강제로 끝낸다")
    fun stuck_cleanup_command_is_killed(output: CapturedOutput) {
        val pidFile = tempDir.resolve("rm.pid")
        api.steps = neverFinishes
        val scanner = scanner(timeout = Duration.ofMillis(300), onRemove = "echo \$\$ > \"$pidFile\"; exec sleep 60")

        messageOf { scanner.scan(target("http://localhost:3000")) }

        val pid = Files.readString(pidFile).trim().toLong()
        Awaitility.await().atMost(Duration.ofSeconds(5)).until { !ProcessHandle.of(pid).map { it.isAlive }.orElse(false) }
        assertThat(output.out).contains("ZAP 컨테이너를 지우지 못했습니다").contains(removedContainer())
    }

    private fun removedContainer() = Files.readAllLines(calls).last().removePrefix("rm -f ").trim()

    @Test
    @DisplayName("컨테이너를 지우지 못하면 점검 결과는 그대로 돌려주고, 손으로 지울 수 있게 컨테이너 이름을 서버 로그에 남긴다")
    fun failed_removal_is_logged_with_the_container_name(output: CapturedOutput) {
        val result = scanner(onRemove = "echo 'Error response from daemon: cannot remove container'; exit 1").scan(target("http://localhost:3000"))

        assertThat(result).isEqualTo("""{"target":"http://localhost:3000"}""")
        assertThat(output.out).contains("ZAP 컨테이너를 지우지 못했습니다").contains(removedContainer()).contains("cannot remove container")
    }

    @Test
    @DisplayName("컨테이너가 이미 없어서 지우지 못한 것은 실패로 남기지 않는다")
    fun already_removed_container_is_not_a_failure(output: CapturedOutput) {
        scanner(onRemove = "echo 'Error response from daemon: No such container: x'; exit 1").scan(target("http://localhost:3000"))

        assertThat(output.out).doesNotContain("ZAP 컨테이너를 지우지 못했습니다")
    }

    @Test
    @DisplayName("점검 도중 스레드가 중단돼도 컨테이너를 지우고 점검 실패로 끝내며 중단 표시를 남긴다")
    fun interrupted_scan_removes_the_container() {
        api.steps = neverFinishes
        val scanner = scanner(timeout = Duration.ofSeconds(60))
        var failure: Throwable? = null
        var stillInterrupted = false
        val thread = Thread {
            try {
                scanner.scan(target("http://localhost:3000"))
            } catch (e: Throwable) {
                failure = e
            }
            stillInterrupted = Thread.currentThread().isInterrupted
        }
        thread.start()
        Awaitility.await().atMost(Duration.ofSeconds(10)).until { api.paths.any { path -> path.startsWith("/JSON/automation/view/planProgress/") } }

        thread.interrupt()
        thread.join(10_000)

        assertThat(thread.isAlive).isFalse()
        assertThat(failure).isInstanceOf(SiteScanFailedException::class.java).hasMessage("점검이 중단됐습니다.")
        assertThat(stillInterrupted).isTrue()
        assertThat(Files.readAllLines(calls).last()).startsWith("rm -f secwatch-zap-")
    }

    @Test
    @DisplayName("Docker를 실행할 수 없으면 점검 실패다")
    fun docker_not_available_fails() {
        val scanner = ZapDockerScanner(tempDir.resolve("no-such-docker").toString(), "zap-image", 1, Duration.ofSeconds(5))

        assertThat(messageOf { scanner.scan(target("http://localhost:3000")) }).isEqualTo("Docker를 실행하지 못했습니다.")
    }

    @Test
    @DisplayName("점검이 끝나면 임시 폴더를 지운다")
    fun work_directory_is_removed() {
        scanner().scan(target("http://localhost:3000"))

        assertThat(Files.exists(workDir)).isFalse()
        assertThat(Files.exists(workDir.parent)).isFalse()
    }

    @Test
    @DisplayName("결과를 쓰는 폴더는 다른 계정이 들어올 수 없는 폴더 안에 둔다")
    fun work_directory_sits_inside_a_private_directory() {
        scanner().scan(target("http://localhost:3000"))

        assertThat(Files.readString(tempDir.resolve("parent-mode.txt")).trim()).isEqualTo("drwx------")
    }

    @Test
    @DisplayName("임시 폴더를 지울 때 그 안의 링크가 가리키는 바깥 파일은 지우지 않는다")
    fun cleanup_does_not_follow_symbolic_links() {
        val outside = Files.createDirectory(tempDir.resolve("outside"))
        val keep = Files.writeString(outside.resolve("keep.txt"), "keep")

        scanner("ln -s \"$outside\" \"\$dir/link\"; echo container-id; exit 0").scan(target("http://localhost:3000"))

        assertThat(Files.exists(keep)).isTrue()
    }
}
