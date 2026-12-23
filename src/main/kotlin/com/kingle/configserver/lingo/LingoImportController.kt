package com.kingle.configserver.lingo

import jakarta.servlet.http.HttpServletRequest
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.server.ResponseStatusException
import java.time.LocalDateTime

// a 는 O/X 면 불리언, 객관식이면 정답 번호. choices·answers·src·box·img 는 기출 문제용(선택).
data class ImportQuestion(
    val id: String? = null,
    val cat: String? = null,
    val q: String? = null,
    val a: Any? = null,
    val exp: String? = null,
    val je: String? = null,
    val choices: List<String>? = null,
    val answers: List<String>? = null,
    val src: String? = null,
    val box: String? = null,
    val img: String? = null,
)

data class ImportSet(
    val set: String? = null,
    val owner: String? = null,
    val subtitle: String? = null,
    val note: String? = null,
    val cats: Map<String, String>? = null,
    val questions: List<ImportQuestion>? = null,
    val noCommon: Boolean? = null,
    val noFlow: Boolean? = null,
)

data class ImportReq(val sets: List<ImportSet>? = null, val docs: Map<String, String>? = null)

/**
 * menu-study(파일) → DB 이관. 여러 번 돌려도 같은 결과(묶음·문제는 set+번호로 덮어쓰기, 이관에 없는 문제는 지우지 않는다).
 * 인증: 서버 X-Api-Key(REPORTS_API_KEY) — 첫 이관 전엔 로그인할 묶음 주인이 없어서 웹 토큰을 쓸 수 없다.
 * 키가 비어 있는 로컬 서버에서만 키 없이 통과(다른 앱 API 와 같은 규칙).
 */
@RestController
@RequestMapping("/api/lingo/admin")
class LingoImportController(
    @Value("\${reports.api-key:}") private val apiKey: String,
    private val service: LingoService,
    private val sets: LingoSetRepository,
    private val questions: LingoQuestionRepository,
    private val docs: LingoDocRepository,
) {
    @PostMapping("/import")
    @Transactional
    fun import(request: HttpServletRequest, @RequestBody req: ImportReq): Map<String, Any> {
        if (apiKey.isNotBlank() && request.getHeader("X-Api-Key") != apiKey) {
            lingoError(HttpStatus.UNAUTHORIZED, "X-Api-Key 가 필요합니다")
        }
        val now = LocalDateTime.now()
        var questionCount = 0
        val skipped = mutableListOf<String>()
        req.sets.orEmpty().forEach { input ->
            val key = LingoRules.normalizeLoginId(input.set) ?: lingoError(HttpStatus.BAD_REQUEST, "set 이 올바르지 않습니다: ${input.set}")
            val cats = input.cats.orEmpty()
            val set = sets.findById(key).orElseGet { LingoSet(setKey = key) }
            set.ownerNm = input.owner?.trim().orEmpty()
            set.subtitle = input.subtitle?.trim().orEmpty()
            set.note = input.note?.trim().orEmpty()
            set.catsJson = service.catsJson(cats)
            set.noCommon = input.noCommon.takeIf { it == true }
            set.noFlow = input.noFlow.takeIf { it == true }
            set.updatedAt = now
            sets.save(set)
            input.questions.orEmpty().forEach { item ->
                val qid = item.id?.trim().orEmpty()
                val clean = LingoRules.cleanQuestion(QuestionInput(item.cat, item.q, item.a, item.exp, item.je, item.choices, item.answers, item.src, item.box, item.img), cats.keys)
                val value = clean.question
                if (qid.isEmpty() || value == null) {
                    skipped.add("$key/$qid: ${clean.error ?: "번호 없음"}")
                    return@forEach
                }
                val row = questions.findBySetKeyAndQid(key, qid) ?: LingoQuestion(setKey = key, qid = qid, source = "IMPORT", createdBy = "import", createdAt = now)
                service.applyClean(row, value)
                row.status = LingoStatus.APPROVED
                row.updatedAt = now
                questions.save(row)
                questionCount++
            }
        }
        req.docs.orEmpty().forEach { (key, body) ->
            docs.save(LingoDoc(docKey = key.take(80), body = body, updatedAt = now))
        }
        return mapOf("sets" to req.sets.orEmpty().size, "questions" to questionCount, "docs" to req.docs.orEmpty().size, "skipped" to skipped)
    }
}

// 회계링고 API 의 오류는 {error: 사유} 로 — 웹 화면이 그대로 보여 준다.
@RestControllerAdvice(basePackageClasses = [LingoImportController::class])
class LingoErrorAdvice {
    @ExceptionHandler(ResponseStatusException::class)
    fun status(e: ResponseStatusException): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(e.statusCode).body(mapOf("error" to (e.reason ?: e.statusCode.toString())))

    @ExceptionHandler(IllegalStateException::class)
    fun failed(e: IllegalStateException): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(mapOf("error" to (e.message ?: "처리하지 못했습니다")))
}
