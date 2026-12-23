package com.kingle.configserver.lingo

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

// 회계링고 규칙 — DB·HTTP 없이 판단만 하는 부분(단위 테스트 대상).

const val COMMON_SET = "common"

// OTP·토큰 정책
const val OTP_TTL_MINUTES = 5L
const val OTP_MAX_ATTEMPTS = 5
const val OTP_RESEND_GAP_SECONDS = 60L
const val OTP_MAX_PER_HOUR = 5L
const val WEB_TOKEN_DAYS = 7L
const val AI_TOKEN_DEFAULT_DAYS = 30L
const val AI_TOKEN_MAX_DAYS = 90L
const val AI_BATCH_MAX = 30

// 입력 길이 상한(구 menu-study server.js cleanQuestion 과 같다)
const val MAX_Q = 1000
const val MAX_EXP = 3000
const val MAX_JE = 1000
const val MAX_CHOICES = 6
const val MAX_CHOICE_TEXT = 500
const val MAX_ANSWERS = 10
const val MAX_ANSWER_TEXT = 100
const val MAX_SRC = 100
const val MAX_BOX = 1500
const val MAX_IMG = 200_000

// 문제 종류: O/X(a = true·false), 객관식(choices + a = 정답 번호 1부터), 주관식(answers = 인정하는 답들)
// a 는 O/X 면 불리언, 객관식이면 숫자라서 Any? 로 받는다.
data class QuestionInput(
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

// choices·answerNo 가 있으면 객관식, answers 가 있으면 주관식, 둘 다 없으면 O/X(a).
data class CleanQuestion(
    val cat: String,
    val q: String,
    val a: Boolean,
    val exp: String,
    val je: String,
    val choices: List<String>? = null,
    val answerNo: Int? = null,
    val answers: List<String>? = null,
    val src: String = "",
    val box: String = "",
    val img: String = "",
)

// 정답 부분만 — 종류별 검증 결과
private data class AnswerPart(val a: Boolean = false, val choices: List<String>? = null, val answerNo: Int? = null, val answers: List<String>? = null, val error: String? = null)

// 성공이면 question, 실패면 error(사람이 읽는 한글 사유) 하나만 채워진다.
data class CleanResult(val question: CleanQuestion? = null, val error: String? = null)

object LingoRules {
    private val loginIdPattern = Regex("^[a-z0-9._-]{2,60}$")
    private val random = SecureRandom()

    fun normalizeLoginId(raw: String?): String? {
        val id = raw?.trim()?.lowercase().orEmpty()
        return id.takeIf { loginIdPattern.matches(it) }
    }

    fun newOtpCode(): String = String.format("%06d", random.nextInt(1_000_000))

    fun newToken(kind: String): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        val prefix = if (kind == LingoTokenKind.AI) "lgai_" else "lgweb_"
        return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun sha256Hex(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    // 같은 문제 판정용 — 공백·문장부호·대소문자 차이는 같은 문장으로 본다.
    fun sameTextKey(text: String): String = text.lowercase().replace(Regex("[\\s\\p{P}\\p{S}]"), "")

    fun cleanQuestion(input: QuestionInput, cats: Set<String>): CleanResult {
        val answer = answerPart(input)
        val problem = textProblem(input, cats) ?: answer.error ?: extraProblem(input)
        if (problem != null) {
            return CleanResult(error = problem)
        }
        val base = CleanQuestion(input.cat!!.trim(), input.q!!.trim(), answer.a, input.exp!!.trim(), input.je?.trim().orEmpty())
        return CleanResult(question = base.copy(choices = answer.choices, answerNo = answer.answerNo, answers = answer.answers, src = input.src?.trim().orEmpty(), box = input.box?.trim().orEmpty(), img = input.img?.trim().orEmpty()))
    }

    private fun textProblem(input: QuestionInput, cats: Set<String>): String? {
        val q = input.q?.trim().orEmpty()
        val exp = input.exp?.trim().orEmpty()
        return when {
            q.isEmpty() -> "문제 문장(q)은 비울 수 없습니다"
            exp.isEmpty() -> "설명(exp)은 비울 수 없습니다"
            input.cat?.trim().orEmpty() !in cats -> "분야(cat)가 올바르지 않습니다. 쓸 수 있는 분야: " + cats.joinToString(", ")
            q.length > MAX_Q -> "문제 문장은 ${MAX_Q}자까지입니다"
            exp.length > MAX_EXP -> "설명은 ${MAX_EXP}자까지입니다"
            (input.je?.trim()?.length ?: 0) > MAX_JE -> "분개 예시는 ${MAX_JE}자까지입니다"
            else -> null
        }
    }

    private fun extraProblem(input: QuestionInput): String? {
        val img = input.img?.trim().orEmpty()
        return when {
            (input.src?.trim()?.length ?: 0) > MAX_SRC -> "출처(src)는 ${MAX_SRC}자까지입니다"
            (input.box?.trim()?.length ?: 0) > MAX_BOX -> "보기 상자(box)는 ${MAX_BOX}자까지입니다"
            img.isNotEmpty() && !img.startsWith("data:image/") -> "그림(img)은 data:image/ 로 시작하는 주소여야 합니다"
            img.length > MAX_IMG -> "그림(img)이 너무 큽니다(${MAX_IMG}자까지)"
            else -> null
        }
    }

    private fun answerPart(input: QuestionInput): AnswerPart {
        if (input.choices != null) {
            return choicePart(input.choices, input.a)
        }
        if (input.answers != null) {
            return textAnswerPart(input.answers)
        }
        val ox = input.a as? Boolean ?: return AnswerPart(error = "정답(a)은 true(O) 또는 false(X) 여야 합니다")
        return AnswerPart(a = ox)
    }

    // 객관식 — 보기 2~6개, 정답 번호는 1~보기 수
    private fun choicePart(raw: List<String>, a: Any?): AnswerPart {
        val choices = raw.map { it.trim() }.filter { it.isNotEmpty() }
        val number = (a as? Number)?.toInt() ?: a?.toString()?.trim()?.toIntOrNull()
        return when {
            choices.size !in 2..MAX_CHOICES -> AnswerPart(error = "객관식 보기(choices)는 2~${MAX_CHOICES}개여야 합니다")
            choices.any { it.length > MAX_CHOICE_TEXT } -> AnswerPart(error = "객관식 보기 하나는 ${MAX_CHOICE_TEXT}자까지입니다")
            number == null || number !in 1..choices.size -> AnswerPart(error = "객관식 정답(a)은 1~${choices.size} 사이 번호여야 합니다")
            else -> AnswerPart(choices = choices, answerNo = number)
        }
    }

    // 주관식 — 인정하는 답 1~10개
    private fun textAnswerPart(raw: List<String>): AnswerPart {
        val answers = raw.map { it.trim() }.filter { it.isNotEmpty() }
        return when {
            answers.size !in 1..MAX_ANSWERS -> AnswerPart(error = "주관식 인정 답(answers)은 1~${MAX_ANSWERS}개여야 합니다")
            answers.any { it.length > MAX_ANSWER_TEXT } -> AnswerPart(error = "주관식 인정 답 하나는 ${MAX_ANSWER_TEXT}자까지입니다")
            else -> AnswerPart(answers = answers)
        }
    }

    // 사람 묶음은 q001…, 공통 묶음은 c001… — 퀴즈에서 두 묶음이 합쳐져도 번호가 겹치지 않게(구 menu-study 와 같다).
    fun qidPrefix(setKey: String): String = if (setKey == COMMON_SET) "c" else "q"

    // 가장 큰 번호 + 1 (접두어가 다르거나 숫자가 아닌 번호는 무시)
    fun nextQid(setKey: String, existing: Collection<String>): String {
        val prefix = qidPrefix(setKey)
        val max = existing.filter { it.startsWith(prefix) }.maxOfOrNull { it.removePrefix(prefix).toIntOrNull() ?: 0 } ?: 0
        return prefix + (max + 1).toString().padStart(3, '0')
    }

    // 묶음 관리 권한: 관리자는 전부, 그 외엔 자기 묶음만(공통 묶음은 관리자만).
    fun canManage(loginId: String, isAdmin: Boolean, setKey: String): Boolean =
        isAdmin || (setKey == loginId && setKey != COMMON_SET)

    fun aiTokenDays(requested: Long?): Long = (requested ?: AI_TOKEN_DEFAULT_DAYS).coerceIn(1, AI_TOKEN_MAX_DAYS)
}
