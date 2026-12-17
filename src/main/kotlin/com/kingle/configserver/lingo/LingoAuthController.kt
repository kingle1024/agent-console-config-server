package com.kingle.configserver.lingo

import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDateTime

data class OtpReq(val loginId: String? = null)
data class VerifyReq(val loginId: String? = null, val code: String? = null)
data class NewAiTokenReq(val label: String? = null, val days: Long? = null)

// admin: 관리자 여부(Jackson 이 is 접두어를 떼므로 처음부터 admin 으로 둔다)
data class MeDto(val loginId: String, val name: String, val admin: Boolean, val hasSet: Boolean, val kind: String)
data class AiTokenDto(val id: Long, val label: String, val createdAt: String, val expiresAt: String, val lastUsedAt: String?, val active: Boolean)

/**
 * 회계링고 로그인 — 아마란스 쪽지 OTP.
 *  POST /api/lingo/auth/otp     {loginId}        → 그 사람 쪽지로 6자리 코드(5분, 1회용)
 *  POST /api/lingo/auth/verify  {loginId, code}  → 웹 토큰(7일). 코드 5번 틀리면 그 코드는 폐기.
 *  POST /api/lingo/auth/logout                    → 지금 토큰 폐기
 *  GET  /api/lingo/me
 * AI 연결 토큰(웹 로그인 상태에서만 발급·폐기):
 *  GET/POST /api/lingo/tokens, DELETE /api/lingo/tokens/{id}
 */
@RestController
@RequestMapping("/api/lingo")
class LingoAuthController(
    private val otps: LingoOtpRepository,
    private val tokens: LingoTokenRepository,
    private val members: LingoMemberRepository,
    private val sets: LingoSetRepository,
    private val access: LingoAccess,
    private val otpSender: LingoOtpSender,
) {
    @PostMapping("/auth/otp")
    @Transactional
    fun requestOtp(@RequestBody req: OtpReq): Map<String, Any> {
        val loginId = LingoRules.normalizeLoginId(req.loginId?.substringBefore('@'))
            ?: lingoError(HttpStatus.BAD_REQUEST, "아마란스 로그인 아이디를 영문·숫자로 입력해 주세요")
        if (!access.canLogin(loginId)) {
            lingoError(HttpStatus.FORBIDDEN, "회계링고에 등록되지 않은 계정입니다. 관리자에게 등록을 요청해 주세요")
        }
        val now = LocalDateTime.now()
        val last = otps.findFirstByLoginIdOrderByIdDesc(loginId)
        if (last != null && last.createdAt.isAfter(now.minusSeconds(OTP_RESEND_GAP_SECONDS))) {
            lingoError(HttpStatus.TOO_MANY_REQUESTS, "방금 코드를 보냈습니다. 쪽지함을 확인하거나 1분 뒤 다시 요청해 주세요")
        }
        if (otps.countByLoginIdAndCreatedAtAfter(loginId, now.minusHours(1)) >= OTP_MAX_PER_HOUR) {
            lingoError(HttpStatus.TOO_MANY_REQUESTS, "1시간에 ${OTP_MAX_PER_HOUR}번까지만 코드를 받을 수 있습니다. 잠시 뒤 다시 시도해 주세요")
        }
        val code = LingoRules.newOtpCode()
        otps.save(LingoOtp(loginId = loginId, codeHash = LingoRules.sha256Hex("$loginId:$code"), createdAt = now, expiresAt = now.plusMinutes(OTP_TTL_MINUTES)))
        otpSender.send(loginId, code)
        return mapOf("ok" to true, "loginId" to loginId, "expiresInSeconds" to OTP_TTL_MINUTES * 60)
    }

    // 코드 오입력 횟수가 롤백되지 않도록 예외 대신 상태코드 응답을 돌려준다(그래서 트랜잭션 안에서 throw 하지 않는다).
    @PostMapping("/auth/verify")
    @Transactional(noRollbackFor = [Exception::class])
    fun verify(@RequestBody req: VerifyReq): Map<String, Any?> {
        val loginId = LingoRules.normalizeLoginId(req.loginId?.substringBefore('@'))
            ?: lingoError(HttpStatus.BAD_REQUEST, "아이디를 확인해 주세요")
        val code = req.code?.filter { it.isDigit() }.orEmpty()
        val now = LocalDateTime.now()
        val otp = otps.findFirstByLoginIdOrderByIdDesc(loginId)
        if (otp == null || otp.usedAt != null || otp.expiresAt.isBefore(now) || otp.attempts >= OTP_MAX_ATTEMPTS) {
            lingoError(HttpStatus.UNAUTHORIZED, "코드가 만료됐거나 이미 썼습니다. 코드를 다시 받아 주세요")
        }
        if (otp.codeHash != LingoRules.sha256Hex("$loginId:$code")) {
            otp.attempts += 1
            otps.save(otp)
            val left = OTP_MAX_ATTEMPTS - otp.attempts
            lingoError(HttpStatus.UNAUTHORIZED, if (left > 0) "코드가 맞지 않습니다(남은 기회 ${left}번)" else "코드를 5번 틀려 폐기했습니다. 코드를 다시 받아 주세요")
        }
        otp.usedAt = now
        otps.save(otp)
        val raw = LingoRules.newToken(LingoTokenKind.WEB)
        tokens.save(LingoToken(tokenHash = LingoRules.sha256Hex(raw), loginId = loginId, kind = LingoTokenKind.WEB, label = "웹 로그인", createdAt = now, expiresAt = now.plusDays(WEB_TOKEN_DAYS)))
        return mapOf("token" to raw, "expiresAt" to now.plusDays(WEB_TOKEN_DAYS).lingoText(), "me" to me(loginId, LingoTokenKind.WEB))
    }

    @PostMapping("/auth/logout")
    @Transactional
    fun logout(request: HttpServletRequest): Map<String, Any> {
        revoke(request.lingoPrincipal().tokenId)
        return mapOf("ok" to true)
    }

    @GetMapping("/me")
    fun meNow(request: HttpServletRequest): MeDto {
        val principal = request.lingoPrincipal()
        return me(principal.loginId, principal.kind)
    }

    @GetMapping("/tokens")
    fun aiTokens(request: HttpServletRequest): List<AiTokenDto> {
        val now = LocalDateTime.now()
        return tokens.findByLoginIdAndKindOrderByIdDesc(request.lingoPrincipal().loginId, LingoTokenKind.AI).map {
            AiTokenDto(it.id!!, it.label, it.createdAt.lingoText(), it.expiresAt.lingoText(), it.lastUsedAt?.lingoText(), it.revokedAt == null && it.expiresAt.isAfter(now))
        }
    }

    @PostMapping("/tokens")
    @Transactional
    fun newAiToken(request: HttpServletRequest, @RequestBody req: NewAiTokenReq): Map<String, Any> {
        val principal = request.lingoPrincipal()
        if (principal.kind != LingoTokenKind.WEB) {
            lingoError(HttpStatus.FORBIDDEN, "AI 연결 토큰은 웹에 로그인해서 발급합니다")
        }
        val now = LocalDateTime.now()
        val days = LingoRules.aiTokenDays(req.days)
        val raw = LingoRules.newToken(LingoTokenKind.AI)
        val label = req.label?.trim()?.take(100)?.ifEmpty { null } ?: "AI 연결"
        val saved = tokens.save(LingoToken(tokenHash = LingoRules.sha256Hex(raw), loginId = principal.loginId, kind = LingoTokenKind.AI, label = label, createdAt = now, expiresAt = now.plusDays(days)))
        return mapOf("id" to saved.id!!, "token" to raw, "label" to label, "expiresAt" to saved.expiresAt.lingoText())
    }

    @DeleteMapping("/tokens/{id}")
    @Transactional
    fun revokeAiToken(request: HttpServletRequest, @PathVariable id: Long): Map<String, Any> {
        val token = tokens.findById(id).orElse(null)
        if (token == null || token.loginId != request.lingoPrincipal().loginId) {
            lingoError(HttpStatus.NOT_FOUND, "토큰이 없습니다")
        }
        revoke(id)
        return mapOf("ok" to true)
    }

    private fun revoke(id: Long) {
        tokens.findById(id).ifPresent {
            it.revokedAt = it.revokedAt ?: LocalDateTime.now()
            tokens.save(it)
        }
    }

    private fun me(loginId: String, kind: String): MeDto {
        val name = sets.findById(loginId).map { it.ownerNm }.orElseGet { members.findById(loginId).map { it.name }.orElse("") }
        return MeDto(loginId, name, access.isAdmin(loginId), loginId != COMMON_SET && sets.existsById(loginId), kind)
    }
}
