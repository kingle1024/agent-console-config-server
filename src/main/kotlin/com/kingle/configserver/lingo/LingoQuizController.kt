package com.kingle.configserver.lingo

import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class NewReportReq(val set: String? = null, val id: String? = null, val reason: String? = null, val comment: String? = null)

/**
 * 퀴즈 화면용(로그인 없이도 됨 — 보기·신고는 공개) — 구 menu-study 의 공개 API 자리.
 *  GET  /api/lingo/sets              묶음 목록(승인·검수대기 문제 수)
 *  GET  /api/lingo/sets/{set}        퀴즈용 묶음(공통 + 그 사람, 승인 문제만)
 *  GET  /api/lingo/docs/glossary     용어 사전
 *  GET  /api/lingo/docs/flow/{set}   회계 흐름 HTML
 *  POST /api/lingo/reports           문제 신고
 */
@RestController
@RequestMapping("/api/lingo")
class LingoQuizController(
    private val service: LingoService,
    private val questions: LingoQuestionRepository,
    private val reports: LingoReportRepository,
    private val docs: LingoDocRepository,
) {
    @GetMapping("/sets")
    fun sets(): List<SetSummaryDto> = service.summaries()

    @GetMapping("/sets/{set}")
    fun quizSet(@PathVariable set: String): QuizSetDto = service.quizSet(set)

    @GetMapping("/docs/glossary")
    fun glossary(): Map<String, Any> = mapOf("json" to doc("glossary"))

    @GetMapping("/docs/flow/{set}")
    fun flow(@PathVariable set: String): Map<String, Any> = mapOf("html" to doc("flow:$set"))

    // 퀴즈는 공통 문제(c001…)와 사람 문제(q001…)가 섞여 나오므로, 그 사람 묶음에 없으면 공통 묶음에서 찾는다.
    @PostMapping("/reports")
    @Transactional
    fun report(request: HttpServletRequest, @RequestBody req: NewReportReq): Map<String, Any> {
        val qid = req.id?.trim().orEmpty()
        val question = listOf(req.set?.trim().orEmpty(), COMMON_SET).firstNotNullOfOrNull { questions.findBySetKeyAndQid(it, qid) }
            ?: lingoError(HttpStatus.BAD_REQUEST, "문제를 찾을 수 없습니다")
        val saved = reports.save(
            LingoReport(
                setKey = question.setKey,
                qid = question.qid,
                reason = req.reason?.trim()?.take(40).orEmpty(),
                comment = req.comment?.trim()?.take(1000).orEmpty(),
                snapshotJson = service.toJson(service.quizDto(question)),
                reporterId = request.lingoPrincipalOrNull()?.loginId,
            )
        )
        return mapOf("ok" to true, "no" to saved.id!!)
    }

    private fun doc(key: String): String = docs.findById(key).map { it.body }.orElseGet { lingoError(HttpStatus.NOT_FOUND, "자료가 아직 없습니다") }
}
