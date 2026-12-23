package com.kingle.configserver.lingo

import com.fasterxml.jackson.annotation.JsonInclude
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

// 퀴즈 화면(구 menu-study quiz.html)이 읽던 모양 그대로 — 화면 코드를 거의 안 바꾸고 옮기기 위해서.
// a = O/X 면 true·false, 객관식이면 정답 번호, 주관식이면 없음(answers). 없는 칸은 응답에서 뺀다.
@JsonInclude(JsonInclude.Include.NON_NULL)
data class QuizQuestionDto(
    val id: String,
    val cat: String,
    val q: String,
    val a: Any?,
    val exp: String,
    val je: String,
    val choices: List<String>? = null,
    val answers: List<String>? = null,
    val src: String? = null,
    val box: String? = null,
    val img: String? = null,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class QuizSetDto(
    val set: String,
    val owner: String,
    val subtitle: String,
    val note: String,
    val cats: Map<String, String>,
    val questions: List<QuizQuestionDto>,
    val noCommon: Boolean? = null,
    val noFlow: Boolean? = null,
)

// 관리 화면용 — 검수 상태·출처까지.
@JsonInclude(JsonInclude.Include.NON_NULL)
data class ManageQuestionDto(
    val id: String,
    val cat: String,
    val q: String,
    val a: Any?,
    val exp: String,
    val je: String,
    val status: String,
    val source: String,
    val createdBy: String?,
    val reviewedBy: String?,
    val createdAt: String,
    val updatedAt: String,
    val choices: List<String>? = null,
    val answers: List<String>? = null,
    val src: String? = null,
    val box: String? = null,
    val img: String? = null,
)

// noFlow = 회계 흐름 문서가 없는 묶음(목록에서 흐름 링크를 숨긴다). false 면 응답에서 뺀다.
@JsonInclude(JsonInclude.Include.NON_NULL)
data class SetSummaryDto(val set: String, val owner: String, val subtitle: String, val approved: Long, val pending: Long, val noFlow: Boolean? = null)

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
    private val textsType = object : TypeReference<List<String>>() {}

    fun cats(set: LingoSet): Map<String, String> = mapper.readValue(set.catsJson, catsType)

    fun catsJson(cats: Map<String, String>): String = mapper.writeValueAsString(cats)

    fun toJson(value: Any): String = mapper.writeValueAsString(value)

    fun requireSet(setKey: String): LingoSet = sets.findById(setKey).orElseGet { lingoError(HttpStatus.NOT_FOUND, "문제 묶음이 없습니다: $setKey") }

    fun requireManage(principal: LingoPrincipal, setKey: String) {
        if (!LingoRules.canManage(principal.loginId, principal.isAdmin, setKey)) {
            lingoError(HttpStatus.FORBIDDEN, "이 묶음을 관리할 권한이 없습니다(자기 묶음만, 공통 묶음은 관리자만)")
        }
    }

    fun choices(question: LingoQuestion): List<String>? = question.choicesJson?.let { mapper.readValue(it, textsType) }

    fun answers(question: LingoQuestion): List<String>? = question.answersJson?.let { mapper.readValue(it, textsType) }

    // 화면에 내려 줄 정답 칸: 객관식 = 번호, 주관식 = 없음, O/X = 불리언
    fun answerValue(question: LingoQuestion): Any? = when {
        question.choicesJson != null -> question.answerNo
        question.answersJson != null -> null
        else -> question.answer
    }

    fun quizDto(question: LingoQuestion) = QuizQuestionDto(
        question.qid, question.cat, question.question, answerValue(question), question.explanation, question.journal,
        choices(question), answers(question), question.src?.ifBlank { null }, question.boxText?.ifBlank { null }, question.imgData?.ifBlank { null },
    )

    fun manageDto(question: LingoQuestion) = ManageQuestionDto(
        question.qid, question.cat, question.question, answerValue(question), question.explanation, question.journal,
        question.status, question.source, question.createdBy, question.reviewedBy,
        question.createdAt.lingoText(), question.updatedAt.lingoText(),
        choices(question), answers(question), question.src?.ifBlank { null }, question.boxText?.ifBlank { null }, question.imgData?.ifBlank { null },
    )

    // 검증된 값을 행에 옮긴다(저장, 이관, AI 추가 공통). 종류가 바뀌면 다른 종류 칸은 비운다.
    fun applyClean(target: LingoQuestion, value: CleanQuestion) {
        target.cat = value.cat
        target.question = value.q
        target.answer = value.a
        target.explanation = value.exp
        target.journal = value.je
        target.choicesJson = value.choices?.let(::toJson)
        target.answerNo = value.answerNo
        target.answersJson = value.answers?.let(::toJson)
        target.src = value.src.ifBlank { null }
        target.boxText = value.box.ifBlank { null }
        target.imgData = value.img.ifBlank { null }
    }

    // 관리 화면은 O/X 칸만 보낼 수 있어, 기존 객관식, 주관식 문제를 고칠 때 보기, 정답 번호, 인정 답, 출처, 보기 상자, 그림을 그대로 둔다.
    fun keepExamFields(existing: LingoQuestion?, input: QuestionInput): QuestionInput {
        if (existing == null) {
            return input
        }
        val kept = input.copy(src = input.src ?: existing.src, box = input.box ?: existing.boxText, img = input.img ?: existing.imgData)
        if (existing.choicesJson != null && input.choices == null && input.answers == null) {
            return kept.copy(choices = choices(existing), a = existing.answerNo)
        }
        if (existing.answersJson != null && input.choices == null && input.answers == null) {
            return kept.copy(answers = answers(existing))
        }
        return kept
    }

    // 퀴즈용 묶음 = 공통(common) 승인 문제 + 그 사람 승인 문제. 분야는 사람 묶음 것이 같은 코드를 덮는다.
    // 시험 기출 묶음처럼 noCommon 이면 공통 문제를 섞지 않는다.
    fun quizSet(setKey: String): QuizSetDto {
        val set = requireSet(setKey)
        val own = questions.findBySetKeyAndStatusOrderByIdAsc(setKey, LingoStatus.APPROVED).map(::quizDto)
        val flags = QuizSetDto(set.setKey, set.ownerNm, set.subtitle, set.note, cats(set), own, set.noCommon.takeIf { it == true }, set.noFlow.takeIf { it == true })
        val common = sets.findById(COMMON_SET).filter { setKey != COMMON_SET && set.noCommon != true }.orElse(null)
        if (common == null) {
            return flags
        }
        val commonQuestions = questions.findBySetKeyAndStatusOrderByIdAsc(COMMON_SET, LingoStatus.APPROVED).map(::quizDto)
        return flags.copy(cats = cats(common) + cats(set), questions = commonQuestions + own)
    }

    fun summaries(): List<SetSummaryDto> = sets.findAllByOrderBySetKeyAsc().map {
        SetSummaryDto(
            it.setKey, it.ownerNm, it.subtitle,
            questions.countBySetKeyAndStatus(it.setKey, LingoStatus.APPROVED),
            questions.countBySetKeyAndStatus(it.setKey, LingoStatus.PENDING),
            it.noFlow.takeIf { flag -> flag == true },
        )
    }
}
