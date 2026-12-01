package com.example.secwatch.project

import com.example.secwatch.common.ErrorCode
import com.example.secwatch.common.SecwatchException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class ProjectManagement(private val projectRepository: ProjectRepository) {

    @Transactional(readOnly = true)
    fun list(): List<Project> = projectRepository.findAll()

    @Transactional(readOnly = true)
    fun get(id: Long): Project =
        projectRepository.findById(id).orElseThrow { SecwatchException(ErrorCode.NOT_FOUND_PROJECT) }

    @Transactional
    fun changeWebhook(id: Long, rawUrl: String) {
        val url = WebhookUrl.validate(rawUrl)
        val project = get(id)
        project.changeWebhook(url)
        projectRepository.save(project)
    }

    /** 점검이 돌고 있으면 끝나기를 기다린 뒤 지운다. 딸린 데이터는 DB가 함께 지운다. */
    @Transactional
    fun delete(id: Long, confirmName: String) {
        val project = projectRepository.findForUpdate(id) ?: throw SecwatchException(ErrorCode.NOT_FOUND_PROJECT)
        if (project.name != confirmName.trim()) throw SecwatchException(ErrorCode.CONFIRM_NAME_MISMATCH)
        projectRepository.delete(project)
    }

    @Transactional
    fun changeSiteScanPath(id: Long, rawPath: String) {
        val path = SiteScanSettings.path(rawPath)
        val project = get(id)
        project.changeSiteScanPath(path)
        projectRepository.save(project)
    }
}
