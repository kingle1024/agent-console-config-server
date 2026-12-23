package com.kingle.configserver.lingo

import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDateTime

data class AiAddReq(val questions: List<QuestionInput>? = null)

// 한 건 결과 — 추가됐으면 id, 아니면 error. index 는 요청 배열 순서(0부터).
data class AiAddResult(val index: Int, val id: String? = null, val error: String? = null)

data class AiGuideDto(
    val loginId: String,
    val set: String,
    val owner: String,
    val subtitle: String,
    val cats: Map<String, String>,
    val maxPerRequest: Int,
    val rules: List<String>,
    val example: Map<String, Any>,
)

// a = O/X 면 true·false, 객관식이면 정답 번호, 주관식이면 null
data class AiQuestionLine(val id: String, val cat: String, val q: String, val a: Any?, val status: String)

/**
 * AI 연결 API — 사람별 AI 토큰(웹에서 발급)으로 호출한다. 할 수 있는 일은 "자기 묶음에 검수 대기 문제 추가" 뿐.
 *  GET  /api/lingo/ai/guide      내 묶음·분야 목록·작성 규칙·요청 예시 (AI 가 먼저 읽는다)
 *  GET  /api/lingo/ai/questions  내 묶음의 기존 문제(중복 피하기용, 검수 대기·반려 포함)
 *  POST /api/lingo/ai/questions  {questions:[{cat,q,a,exp,je}]} 최대 30건 → 건별 결과, PENDING 으로 저장
 * 묶음 = 토큰 주인 로그인ID 의 묶음. 다른 사람·공통 묶음에는 쓸 수 없다.
 */
@RestController
@RequestMapping("/api/lingo/ai")
class LingoAiController(
    private val service: LingoService,
    private val questions: LingoQuestionRepository,
) {
    @GetMapping("/guide")
    fun guide(request: HttpServletRequest): AiGuideDto {
        val set = ownSet(request)
        return AiGuideDto(
            loginId = set.setKey,
            set = set.setKey,
            owner = set.ownerNm,
            subtitle = set.subtitle,
            cats = service.cats(set),
            maxPerRequest = AI_BATCH_MAX,
            rules = listOf(
                "문제는 O/X 한 문장입니다. a=true 면 정답 O(맞는 말), a=false 면 정답 X(틀린 말).",
                "시험 기출처럼 객관식이면 choices(보기 문장 배열)와 a(정답 번호, 1부터)를, 주관식이면 answers(정답으로 인정할 답 배열)를 보냅니다. 보기 상자 글은 box, 출처는 src 에 넣습니다.",
                "cat 은 cats 의 키(왼쪽 값) 중 하나여야 합니다.",
                "exp 는 왜 O/X 인지 회계 원리부터 설명합니다(틀렸을 때 보여 줍니다). 계정은 '외화환산이익(840)'처럼 이름과 함께 씁니다.",
                "je 는 분개 예시(선택)입니다. 형식: 차) 계정 금액 / 대) 계정 금액",
                "추가한 문제는 검수 대기(PENDING)로 들어가고, 묶음 주인이 웹에서 승인해야 퀴즈에 나옵니다.",
                "같은 문장(공백·문장부호 무시)이 이미 있으면 그 건만 거절됩니다. 먼저 GET /api/lingo/ai/questions 로 기존 문제를 확인하세요.",
            ),
            example = mapOf(
                "questions" to listOf(
                    mapOf(
                        "cat" to (service.cats(set).keys.firstOrNull() ?: "기초"),
                        "q" to "외상으로 산 물건 대금을 보통예금에서 지급하면 차) 외상매입금 / 대) 보통예금 으로 분개한다.",
                        "a" to true,
                        "exp" to "갚을 의무(부채)가 줄어드니 차변에 외상매입금, 돈이 나가니 대변에 보통예금입니다.",
                        "je" to "차) 외상매입금 / 대) 보통예금",
                    )
                )
            ),
        )
    }

    @GetMapping("/questions")
    fun list(request: HttpServletRequest): List<AiQuestionLine> =
        questions.findBySetKeyOrderByIdAsc(ownSet(request).setKey).map { AiQuestionLine(it.qid, it.cat, it.question, service.answerValue(it), it.status) }

    @PostMapping("/questions")
    @Transactional
    fun add(request: HttpServletRequest, @RequestBody req: AiAddReq): Map<String, Any> {
        val principal = request.lingoPrincipal()
        val set = ownSet(request)
        val inputs = req.questions.orEmpty()
        if (inputs.isEmpty() || inputs.size > AI_BATCH_MAX) {
            lingoError(HttpStatus.BAD_REQUEST, "questions 는 1~${AI_BATCH_MAX}건이어야 합니다")
        }
        val cats = service.cats(set).keys
        val existing = questions.findBySetKeyOrderByIdAsc(set.setKey)
        val seenText = existing.map { LingoRules.sameTextKey(it.question) }.toMutableSet()
        val qids = existing.map { it.qid }.toMutableList()
        val now = LocalDateTime.now()
        val results = inputs.mapIndexed { index, input ->
            val clean = LingoRules.cleanQuestion(input, cats)
            val value = clean.question
            when {
                value == null -> AiAddResult(index, error = clean.error)
                !seenText.add(LingoRules.sameTextKey(value.q)) -> AiAddResult(index, error = "같은 문장의 문제가 이미 있습니다")
                else -> {
                    val qid = LingoRules.nextQid(set.setKey, qids)
                    qids.add(qid)
                    val row = LingoQuestion(setKey = set.setKey, qid = qid, status = LingoStatus.PENDING, source = "AI", createdBy = principal.loginId, createdAt = now, updatedAt = now)
                    service.applyClean(row, value)
                    questions.save(row)
                    AiAddResult(index, id = qid)
                }
            }
        }
        return mapOf(
            "set" to set.setKey,
            "added" to results.count { it.id != null },
            "rejected" to results.count { it.error != null },
            "results" to results,
            "note" to "추가한 문제는 검수 대기입니다. 묶음 주인이 웹 [문제 관리]에서 승인하면 퀴즈에 나옵니다.",
        )
    }

    private fun ownSet(request: HttpServletRequest): LingoSet {
        val loginId = request.lingoPrincipal().loginId
        if (loginId == COMMON_SET) {
            lingoError(HttpStatus.FORBIDDEN, "공통 묶음에는 AI 로 추가할 수 없습니다")
        }
        return service.requireSet(loginId)
    }
}
