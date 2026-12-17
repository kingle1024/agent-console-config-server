package com.kingle.configserver.lingo

import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.ObjectMapper
import java.time.LocalDateTime

data class ReviewReq(val status: String? = null)
data class ReportStatusReq(val status: String? = null, val memo: String? = null)
data class MemberReq(val loginId: String? = null, val name: String? = null, val role: String? = null)

data class ManageSetDto(
    val set: String,
    val owner: String,
    val subtitle: String,
    val cats: Map<String, String>,
    val questions: List<ManageQuestionDto>,
)

data class ReportDto(
    val no: Long,
    val time: String,
    val set: String,
    val id: String,
    val reason: String,
    val comment: String,
    val snapshot: Any?,
    val reporter: String?,
    val status: String,
    val memo: String,
    val handled: String?,
    val handledBy: String?,
    // 지금 문제(승인 여부 무관). 지워졌으면 null — 화면이 "신고 뒤 수정됨/삭제됨"을 표시한다.
    val current: QuizQuestionDto?,
)

data class MemberDto(val loginId: String, val name: String, val role: String, val createdAt: String)

/**
 * 문제 관리(묶음 주인 = 자기 묶음, 관리자 = 전부) — 구 menu-study 관리자 화면(이 PC 전용)을 로그인 기반으로 옮긴 것.
 *  - 사람이 화면에서 저장한 문제는 바로 승인(APPROVED), AI 가 넣은 문제는 여기서 승인/반려(review).
 *  - 신고는 주인은 자기 묶음 것만, 관리자는 전부 본다.
 */
@RestController
@RequestMapping("/api/lingo")
class LingoManageController(
    private val service: LingoService,
    private val questions: LingoQuestionRepository,
    private val reports: LingoReportRepository,
    private val members: LingoMemberRepository,
    private val mapper: ObjectMapper,
) {
    @GetMapping("/manage/sets")
    fun manageableSets(request: HttpServletRequest): List<SetSummaryDto> {
        val principal = request.lingoPrincipal()
        return service.summaries().filter { LingoRules.canManage(principal.loginId, principal.isAdmin, it.set) }
    }

    @GetMapping("/manage/sets/{set}")
    fun manageSet(request: HttpServletRequest, @PathVariable set: String): ManageSetDto {
        service.requireManage(request.lingoPrincipal(), set)
        val found = service.requireSet(set)
        return ManageSetDto(found.setKey, found.ownerNm, found.subtitle, service.cats(found), questions.findBySetKeyOrderByIdAsc(set).map(service::manageDto))
    }

    // qid 가 new 면 새 문제(다음 번호로)
    @PutMapping("/manage/sets/{set}/questions/{qid}")
    @Transactional
    fun save(request: HttpServletRequest, @PathVariable set: String, @PathVariable qid: String, @RequestBody input: QuestionInput): ManageQuestionDto {
        val principal = request.lingoPrincipal()
        service.requireManage(principal, set)
        val found = service.requireSet(set)
        val clean = LingoRules.cleanQuestion(input, service.cats(found).keys)
        val value = clean.question ?: lingoError(HttpStatus.BAD_REQUEST, clean.error!!)
        val now = LocalDateTime.now()
        val target = if (qid == "new") newQuestion(set, principal.loginId, now) else requireQuestion(set, qid)
        target.cat = value.cat
        target.question = value.q
        target.answer = value.a
        target.explanation = value.exp
        target.journal = value.je
        target.status = LingoStatus.APPROVED
        target.reviewedBy = principal.loginId
        target.updatedAt = now
        return service.manageDto(questions.save(target))
    }

    @DeleteMapping("/manage/sets/{set}/questions/{qid}")
    @Transactional
    fun delete(request: HttpServletRequest, @PathVariable set: String, @PathVariable qid: String): Map<String, Any> {
        service.requireManage(request.lingoPrincipal(), set)
        questions.delete(requireQuestion(set, qid))
        return mapOf("ok" to true)
    }

    @PostMapping("/manage/sets/{set}/questions/{qid}/review")
    @Transactional
    fun review(request: HttpServletRequest, @PathVariable set: String, @PathVariable qid: String, @RequestBody req: ReviewReq): ManageQuestionDto {
        val principal = request.lingoPrincipal()
        service.requireManage(principal, set)
        val status = req.status?.uppercase()
        if (status != LingoStatus.APPROVED && status != LingoStatus.REJECTED && status != LingoStatus.PENDING) {
            lingoError(HttpStatus.BAD_REQUEST, "상태는 APPROVED / REJECTED / PENDING 중 하나입니다")
        }
        val target = requireQuestion(set, qid)
        target.status = status
        target.reviewedBy = principal.loginId
        target.updatedAt = LocalDateTime.now()
        return service.manageDto(questions.save(target))
    }

    @GetMapping("/manage/reports")
    fun reportList(request: HttpServletRequest): List<ReportDto> {
        val principal = request.lingoPrincipal()
        val list = if (principal.isAdmin) reports.findAllByOrderByIdDesc() else reports.findBySetKeyOrderByIdDesc(principal.loginId)
        return list.map(::reportDto)
    }

    @PostMapping("/manage/reports/{no}")
    @Transactional
    fun reportStatus(request: HttpServletRequest, @PathVariable no: Long, @RequestBody req: ReportStatusReq): ReportDto {
        val principal = request.lingoPrincipal()
        val report = reports.findById(no).orElse(null) ?: lingoError(HttpStatus.NOT_FOUND, "신고가 없습니다")
        service.requireManage(principal, report.setKey)
        if (req.status !in setOf("open", "done", "rejected")) {
            lingoError(HttpStatus.BAD_REQUEST, "상태는 open / done / rejected 중 하나입니다")
        }
        report.status = req.status!!
        report.memo = req.memo?.trim()?.take(500).orEmpty()
        report.handledBy = principal.loginId
        report.handledAt = LocalDateTime.now()
        return reportDto(reports.save(report))
    }

    @GetMapping("/admin/members")
    fun memberList(request: HttpServletRequest): List<MemberDto> {
        requireAdmin(request)
        return members.findAllByOrderByLoginIdAsc().map { MemberDto(it.loginId, it.name, it.role, it.createdAt.lingoText()) }
    }

    @PostMapping("/admin/members")
    @Transactional
    fun saveMember(request: HttpServletRequest, @RequestBody req: MemberReq): MemberDto {
        requireAdmin(request)
        val loginId = LingoRules.normalizeLoginId(req.loginId) ?: lingoError(HttpStatus.BAD_REQUEST, "로그인 아이디를 확인해 주세요")
        val role = if (req.role?.uppercase() == "ADMIN") "ADMIN" else "USER"
        val member = members.findById(loginId).orElseGet { LingoMember(loginId = loginId) }
        member.name = req.name?.trim()?.take(60).orEmpty()
        member.role = role
        val saved = members.save(member)
        return MemberDto(saved.loginId, saved.name, saved.role, saved.createdAt.lingoText())
    }

    @DeleteMapping("/admin/members/{loginId}")
    @Transactional
    fun deleteMember(request: HttpServletRequest, @PathVariable loginId: String): Map<String, Any> {
        requireAdmin(request)
        members.deleteById(loginId)
        return mapOf("ok" to true)
    }

    private fun requireAdmin(request: HttpServletRequest) {
        if (!request.lingoPrincipal().isAdmin) {
            lingoError(HttpStatus.FORBIDDEN, "관리자만 할 수 있습니다")
        }
    }

    private fun requireQuestion(set: String, qid: String): LingoQuestion =
        questions.findBySetKeyAndQid(set, qid) ?: lingoError(HttpStatus.NOT_FOUND, "문제를 찾을 수 없습니다: $set/$qid")

    private fun newQuestion(set: String, loginId: String, now: LocalDateTime): LingoQuestion {
        val qid = LingoRules.nextQid(set, questions.findBySetKeyOrderByIdAsc(set).map { it.qid })
        return LingoQuestion(setKey = set, qid = qid, source = "MANUAL", createdBy = loginId, createdAt = now)
    }

    private fun reportDto(report: LingoReport): ReportDto {
        val current = questions.findBySetKeyAndQid(report.setKey, report.qid)?.let(service::quizDto)
        return ReportDto(
            report.id!!, report.createdAt.lingoText(), report.setKey, report.qid, report.reason, report.comment,
            mapper.readValue(report.snapshotJson, Map::class.java), report.reporterId, report.status, report.memo,
            report.handledAt?.lingoText(), report.handledBy, current,
        )
    }
}
