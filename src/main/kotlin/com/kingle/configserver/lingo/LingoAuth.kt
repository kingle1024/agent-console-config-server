package com.kingle.configserver.lingo

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.config.annotation.CorsRegistry
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import java.time.LocalDateTime

// 요청한 사람 — 토큰에서 풀어 낸 값. 컨트롤러는 request attribute 로 받는다.
data class LingoPrincipal(val loginId: String, val isAdmin: Boolean, val kind: String, val tokenId: Long)

const val LINGO_PRINCIPAL_ATTR = "lingo.principal"

/**
 * 누가 로그인할 수 있고 누가 관리자인지.
 *  - 로그인 가능 = 관리자(LINGO_ADMINS) ∪ 묶음 주인(lingo_set.set_key) ∪ lingo_member 등록자
 *  - 관리자 = LINGO_ADMINS(쉼표 구분 로그인ID) ∪ lingo_member.role=ADMIN
 * 아무나 로그인ID 를 넣어 쪽지 폭탄을 보내지 못하게, 로그인 가능한 사람에게만 OTP 를 보낸다.
 */
@Component
class LingoAccess(
    @Value("\${lingo.admins:}") adminsRaw: String,
    private val sets: LingoSetRepository,
    private val members: LingoMemberRepository,
) {
    private val envAdmins: Set<String> = adminsRaw.split(",").mapNotNull { LingoRules.normalizeLoginId(it) }.toSet()

    fun isAdmin(loginId: String): Boolean =
        loginId in envAdmins || members.findById(loginId).map { it.role == "ADMIN" }.orElse(false)

    fun canLogin(loginId: String): Boolean =
        loginId in envAdmins || members.existsById(loginId) || (loginId != COMMON_SET && sets.existsById(loginId))
}

/**
 * /api/lingo/ 아래 인증 — Authorization: Bearer <토큰>. 토큰은 SHA-256 해시로 찾는다.
 *  - 로그인(OTP 요청·확인)과 이관(admin/import, 자체 검사)은 토큰 없이 들어온다.
 *  - 보기(묶음 목록·퀴즈·용어·흐름 GET)와 문제 신고(POST reports)는 로그인 없이도 된다(사용자 결정 2026-12-17:
 *    "문제 추가할 때만 인증, 다른 사람 문제 보는 건 상관없음"). 토큰을 같이 보내면 신고자로 기록한다.
 *  - 추가·수정·검수·신고 처리·토큰 발급·AI 추가는 로그인 필수.
 *  - AI 토큰은 /api/lingo/ai/ 아래 만 쓸 수 있다(퀴즈·관리·토큰 발급 불가).
 * 기존 앱 API 의 X-Api-Key(ReportApiSecurity) 와는 경로가 겹치지 않는다 — 브라우저(Vercel)에 그 키를 둘 수 없어서다.
 */
@Configuration
class LingoAuth(
    private val tokens: LingoTokenRepository,
    private val access: LingoAccess,
    @Value("\${lingo.web-origins:*}") private val webOrigins: String,
) : WebMvcConfigurer {
    private val openPaths = setOf("/api/lingo/auth/otp", "/api/lingo/auth/verify", "/api/lingo/admin/import")
    private val publicReadPaths = listOf(Regex("^/api/lingo/sets(/[^/]+)?$"), Regex("^/api/lingo/docs/.+$"))

    // 로그인 없이 되는 요청: 보기(GET) + 문제 신고(POST)
    private fun isPublic(request: HttpServletRequest): Boolean {
        val uri = request.requestURI
        return (request.method == "GET" && publicReadPaths.any { it.matches(uri) }) ||
            (request.method == "POST" && uri == "/api/lingo/reports")
    }

    override fun addCorsMappings(registry: CorsRegistry) {
        val origins = webOrigins.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toTypedArray()
        registry.addMapping("/api/lingo/**")
            .allowedOriginPatterns(*origins)
            .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
            .allowedHeaders("*")
            .maxAge(3600)
    }

    override fun addInterceptors(registry: InterceptorRegistry) {
        registry.addInterceptor(object : HandlerInterceptor {
            override fun preHandle(request: HttpServletRequest, response: HttpServletResponse, handler: Any): Boolean {
                if (request.method == "OPTIONS" || request.requestURI in openPaths) {
                    return true
                }
                val principal = resolve(request.getHeader("Authorization"))
                if (principal == null && isPublic(request)) {
                    return true
                }
                if (principal == null) {
                    return deny(response, 401, "로그인이 필요합니다(토큰이 없거나 만료·폐기됨)")
                }
                if (principal.kind == LingoTokenKind.AI && !request.requestURI.startsWith("/api/lingo/ai/")) {
                    return deny(response, 403, "AI 연결 토큰으로는 /api/lingo/ai/ 아래 API 만 쓸 수 있습니다")
                }
                request.setAttribute(LINGO_PRINCIPAL_ATTR, principal)
                return true
            }
        }).addPathPatterns("/api/lingo/**")
    }

    private fun resolve(header: String?): LingoPrincipal? {
        val raw = header?.removePrefix("Bearer ")?.trim().orEmpty()
        if (raw.isEmpty()) {
            return null
        }
        val token = tokens.findByTokenHash(LingoRules.sha256Hex(raw)) ?: return null
        val now = LocalDateTime.now()
        if (token.revokedAt != null || token.expiresAt.isBefore(now)) {
            return null
        }
        // 마지막 사용 시각은 1분 단위로만 갱신 — 퀴즈 한 판에 매번 UPDATE 가 나가지 않게.
        if (token.lastUsedAt == null || token.lastUsedAt!!.isBefore(now.minusMinutes(1))) {
            token.lastUsedAt = now
            tokens.save(token)
        }
        return LingoPrincipal(token.loginId, access.isAdmin(token.loginId), token.kind, token.id!!)
    }

    private fun deny(response: HttpServletResponse, status: Int, message: String): Boolean {
        response.status = status
        response.contentType = "application/json;charset=UTF-8"
        response.writer.write("{\"error\":\"" + message.replace("\"", "'") + "\"}")
        return false
    }
}
