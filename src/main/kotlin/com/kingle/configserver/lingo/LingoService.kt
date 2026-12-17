package com.kingle.configserver.lingo

import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

// 퀴즈 화면(구 menu-study quiz.html)이 읽던 모양 그대로 — 화면 코드를 거의 안 바꾸고 옮기기 위해서.
data class QuizQuestionDto(val id: String, val cat: String, val q: String, val a: Boolean, val exp: String, val je: String)

data class QuizSetDto(
    val set: String,
    val owner: String,
    val subtitle: String,
    val note: String,
    val cats: Map<String, String>,
    val questions: List<QuizQuestionDto>,
)

// 관리 화면용 — 검수 상태·출처까지.
data class ManageQuestionDto(
    val id: String,
    val cat: String,
    val q: String,
    val a: Boolean,
    val exp: String,
    val je: String,
    val status: String,
    val source: String,
    val createdBy: String?,
    val reviewedBy: String?,
    val createdAt: String,
    val updatedAt: String,
)

data class SetSummaryDto(val set: String, val owner: String, val subtitle: String, val approved: Long, val pending: Long)

fun lingoError(status: HttpStatus, message: String): Nothing = throw ResponseStatusException(status, message)

// 로그인 없이도 되는 API(신고)에서 쓴다 — 토큰을 보냈으면 그 사람, 아니면 null.
fun HttpServletRequest.lingoPrincipalOrNull(): LingoPrincipal? = getAttribute(LINGO_PRINCIPAL_ATTR) as? LingoPrincipal

fun HttpServletRequest.lingoPrincipal(): LingoPrincipal =
    getAttribute(LINGO_PRINCIPAL_ATTR) as? LingoPrincipal ?: lingoError(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다")

private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
fun LocalDateTime.lingoText(): String = format(timeFormat)

@Service
class LingoService(
    private val sets: LingoSetRepository,
    private val questions: LingoQuestionRepository,
    private val mapper: ObjectMapper,
) {
    private val catsType = object : TypeReference<LinkedHashMap<String, String>>() {}

    fun cats(set: LingoSet): Map<String, String> = mapper.readValue(set.catsJson, catsType)

    fun catsJson(cats: Map<String, String>): String = mapper.writeValueAsString(cats)

    fun toJson(value: Any): String = mapper.writeValueAsString(value)

    fun requireSet(setKey: String): LingoSet = sets.findById(setKey).orElseGet { lingoError(HttpStatus.NOT_FOUND, "문제 묶음이 없습니다: $setKey") }

    fun requireManage(principal: LingoPrincipal, setKey: String) {
        if (!LingoRules.canManage(principal.loginId, principal.isAdmin, setKey)) {
            lingoError(HttpStatus.FORBIDDEN, "이 묶음을 관리할 권한이 없습니다(자기 묶음만, 공통 묶음은 관리자만)")
        }
    }

    fun quizDto(question: LingoQuestion) =
        QuizQuestionDto(question.qid, question.cat, question.question, question.answer, question.explanation, question.journal)

    fun manageDto(question: LingoQuestion) = ManageQuestionDto(
        question.qid, question.cat, question.question, question.answer, question.explanation, question.journal,
        question.status, question.source, question.createdBy, question.reviewedBy,
        question.createdAt.lingoText(), question.updatedAt.lingoText(),
    )

    // 퀴즈용 묶음 = 공통(common) 승인 문제 + 그 사람 승인 문제. 분야는 사람 묶음 것이 같은 코드를 덮는다.
    fun quizSet(setKey: String): QuizSetDto {
        val set = requireSet(setKey)
        val own = questions.findBySetKeyAndStatusOrderByIdAsc(setKey, LingoStatus.APPROVED).map(::quizDto)
        val common = sets.findById(COMMON_SET).filter { setKey != COMMON_SET }.orElse(null)
        if (common == null) {
            return QuizSetDto(set.setKey, set.ownerNm, set.subtitle, set.note, cats(set), own)
        }
        val commonQuestions = questions.findBySetKeyAndStatusOrderByIdAsc(COMMON_SET, LingoStatus.APPROVED).map(::quizDto)
        return QuizSetDto(set.setKey, set.ownerNm, set.subtitle, set.note, cats(common) + cats(set), commonQuestions + own)
    }

    fun summaries(): List<SetSummaryDto> = sets.findAllByOrderBySetKeyAsc().map {
        SetSummaryDto(
            it.setKey, it.ownerNm, it.subtitle,
            questions.countBySetKeyAndStatus(it.setKey, LingoStatus.APPROVED),
            questions.countBySetKeyAndStatus(it.setKey, LingoStatus.PENDING),
        )
    }
}
