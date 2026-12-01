package com.example.secwatch.project

import com.example.secwatch.common.ErrorCode
import com.example.secwatch.common.SecwatchException
import com.example.secwatch.support.MySqlIntegrationTest
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.JdbcTemplate

@DisplayName("프로젝트 조회와 알림 설정")
class ProjectManagementTest : MySqlIntegrationTest() {
    @Autowired lateinit var jdbcTemplate: JdbcTemplate

    @Autowired lateinit var projectManagement: ProjectManagement

    private var projectId = 0L

    @BeforeEach
    fun seed() {
        jdbcTemplate.update("delete from project")
        jdbcTemplate.update("insert into project(name, domain) values ('t', 'm.example.com')")
        projectId = jdbcTemplate.queryForObject("select id from project", Long::class.java)!!
    }

    private fun rawWebhook(): String? =
        jdbcTemplate.queryForObject("select webhook_url from project where id = ?", String::class.java, projectId)

    private fun storedWebhook() = decrypted(rawWebhook())

    @Test
    @DisplayName("등록된 프로젝트를 모두 돌려준다")
    fun lists_all_projects() {
        assertThat(projectManagement.list()).extracting<String> { it.domain }.containsExactly("m.example.com")
    }

    @Test
    @DisplayName("id로 프로젝트 하나를 찾는다")
    fun gets_project_by_id() {
        assertThat(projectManagement.get(projectId).domain).isEqualTo("m.example.com")
    }

    @Test
    @DisplayName("없는 id로 찾으면 프로젝트를 찾을 수 없다는 오류가 난다")
    fun get_missing_project_fails() {
        assertThatThrownBy { projectManagement.get(projectId + 999) }
            .isInstanceOfSatisfying(SecwatchException::class.java) { assertThat(it.errorCode).isEqualTo(ErrorCode.NOT_FOUND_PROJECT) }
            .hasMessage("프로젝트를 찾을 수 없습니다.")
    }

    @Test
    @DisplayName("올바른 디스코드 주소는 저장한다")
    fun changes_webhook() {
        projectManagement.changeWebhook(projectId, "https://discord.com/api/webhooks/1/a")
        assertThat(storedWebhook()).isEqualTo("https://discord.com/api/webhooks/1/a")
    }

    @Test
    @DisplayName("디스코드 주소가 아니면 거부하고 저장하지 않는다")
    fun rejects_invalid_webhook() {
        assertThatThrownBy { projectManagement.changeWebhook(projectId, "https://evil.example.com/api/webhooks/1/a") }
            .isInstanceOfSatisfying(SecwatchException::class.java) { assertThat(it.errorCode).isEqualTo(ErrorCode.INVALID_WEBHOOK_URL) }
        assertThat(storedWebhook()).isNull()
    }

    @Test
    @DisplayName("없는 프로젝트의 알림을 바꾸면 프로젝트를 찾을 수 없다는 오류가 난다")
    fun change_webhook_of_missing_project_fails() {
        assertThatThrownBy { projectManagement.changeWebhook(projectId + 999, "https://discord.com/api/webhooks/1/a") }
            .isInstanceOfSatisfying(SecwatchException::class.java) { assertThat(it.errorCode).isEqualTo(ErrorCode.NOT_FOUND_PROJECT) }
    }

    private fun storedSiteScanColumns(): Map<String, Any?> =
        jdbcTemplate.queryForMap("select site_scan_path from project where id = ?", projectId)

    @Test
    @DisplayName("사이트 점검 시작 경로를 저장하고, 비우면 지운다")
    fun changes_site_scan_path() {
        projectManagement.changeSiteScanPath(projectId, " /app ")
        assertThat(storedSiteScanColumns()["site_scan_path"]).isEqualTo("/app")

        projectManagement.changeSiteScanPath(projectId, "")
        assertThat(storedSiteScanColumns()["site_scan_path"]).isNull()
    }

    @Test
    @DisplayName("틀린 시작 경로는 거부하고 저장하지 않는다")
    fun rejects_invalid_site_scan_path() {
        assertThatThrownBy { projectManagement.changeSiteScanPath(projectId, "//evil.example.com") }
            .isInstanceOfSatisfying(SecwatchException::class.java) { assertThat(it.errorCode).isEqualTo(ErrorCode.INVALID_SITE_SCAN_PATH) }
        assertThat(storedSiteScanColumns()["site_scan_path"]).isNull()
    }

    @Test
    @DisplayName("웹훅 주소는 DB에 암호화해 저장하고, 읽을 때는 원래 값으로 돌려준다")
    fun webhook_is_encrypted_in_the_database() {
        projectManagement.changeWebhook(projectId, "https://discord.com/api/webhooks/1/secret-token")

        assertThat(rawWebhook()).startsWith("v1:").doesNotContain("secret-token").doesNotContain("discord")
        assertThat(projectManagement.get(projectId).webhookUrl).isEqualTo("https://discord.com/api/webhooks/1/secret-token")
    }

    @Test
    @DisplayName("검사를 통과하는 가장 긴 웹훅 주소도 암호화해 저장하고 그대로 읽는다")
    fun longest_allowed_webhook_fits_after_encryption() {
        val prefix = "https://discord.com/api/webhooks/"
        val longest = prefix + "가".repeat(500 - prefix.length)

        projectManagement.changeWebhook(projectId, longest)

        assertThat(projectManagement.get(projectId).webhookUrl).isEqualTo(longest)
    }

    @Test
    @DisplayName("이름을 정확히 입력하면 프로젝트와 딸린 의존성을 함께 지운다")
    fun deletes_project_with_its_dependencies() {
        jdbcTemplate.update("insert into dependency(project_id, ecosystem, name, version) values (?, 'npm', 'lodash', '4.17.20')", projectId)

        projectManagement.delete(projectId, " t ")

        assertThat(jdbcTemplate.queryForObject("select count(*) from project", Int::class.java)).isZero()
        assertThat(jdbcTemplate.queryForObject("select count(*) from dependency", Int::class.java)).isZero()
    }

    @Test
    @DisplayName("이름이 다르면 지우지 않고 확인 이름 오류가 난다")
    fun rejects_delete_with_wrong_name() {
        assertThatThrownBy { projectManagement.delete(projectId, "other") }
            .isInstanceOfSatisfying(SecwatchException::class.java) { assertThat(it.errorCode).isEqualTo(ErrorCode.CONFIRM_NAME_MISMATCH) }
        assertThat(jdbcTemplate.queryForObject("select count(*) from project", Int::class.java)).isEqualTo(1)
    }

    @Test
    @DisplayName("없는 프로젝트를 지우면 프로젝트를 찾을 수 없다는 오류가 난다")
    fun delete_missing_project_fails() {
        assertThatThrownBy { projectManagement.delete(projectId + 999, "t") }
            .isInstanceOfSatisfying(SecwatchException::class.java) { assertThat(it.errorCode).isEqualTo(ErrorCode.NOT_FOUND_PROJECT) }
    }
}
