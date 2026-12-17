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

data class QuestionInput(
    val cat: String? = null,
    val q: String? = null,
    val a: Boolean? = null,
    val exp: String? = null,
    val je: String? = null,
)

data class CleanQuestion(val cat: String, val q: String, val a: Boolean, val exp: String, val je: String)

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
        val q = input.q?.trim().orEmpty()
        val exp = input.exp?.trim().orEmpty()
        val cat = input.cat?.trim().orEmpty()
        val problem = when {
            q.isEmpty() -> "문제 문장(q)은 비울 수 없습니다"
            exp.isEmpty() -> "설명(exp)은 비울 수 없습니다"
            input.a == null -> "정답(a)은 true(O) 또는 false(X) 여야 합니다"
            cat !in cats -> "분야(cat)가 올바르지 않습니다. 쓸 수 있는 분야: " + cats.joinToString(", ")
            q.length > MAX_Q -> "문제 문장은 ${MAX_Q}자까지입니다"
            exp.length > MAX_EXP -> "설명은 ${MAX_EXP}자까지입니다"
            (input.je?.trim()?.length ?: 0) > MAX_JE -> "분개 예시는 ${MAX_JE}자까지입니다"
            else -> null
        }
        if (problem != null) {
            return CleanResult(error = problem)
        }
        return CleanResult(question = CleanQuestion(cat, q, input.a!!, exp, input.je?.trim().orEmpty()))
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
