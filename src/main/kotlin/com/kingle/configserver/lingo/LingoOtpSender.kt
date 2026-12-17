package com.kingle.configserver.lingo

import com.kingle.configserver.memo.MemoController
import com.kingle.configserver.memo.MemoReq
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException

// OTP 를 본인에게 전달하는 길. 운영은 아마란스 쪽지, 테스트는 가짜로 바꿔 끼운다.
fun interface LingoOtpSender {
    // 실패면 사람이 읽을 사유를 담아 예외를 던진다.
    fun send(loginId: String, code: String)
}

/**
 * 아마란스 쪽지로 OTP 발송 — 이미 운영 중인 /api/memo 발송 코드(MemoController.send)를 그대로 쓴다.
 * 발신자도 본인(로그인ID)으로 둔다: 남의 이름으로 OTP 쪽지가 가지 않게(쪽지함에서 "나에게 온 쪽지"로 보인다).
 * 쪽지는 그 계정 주인만 읽을 수 있으니, 코드를 입력했다는 것 자체가 아마란스 계정 주인이라는 증명이 된다.
 */
@Component
class AmaranthMemoOtpSender(private val memo: MemoController) : LingoOtpSender {
    override fun send(loginId: String, code: String) {
        val content = "[회계링고] 로그인 코드: $code\n" +
            "${OTP_TTL_MINUTES}분 안에 회계링고 로그인 화면에 입력하세요. 한 번만 쓸 수 있습니다.\n" +
            "직접 요청하지 않았다면 이 쪽지는 무시하세요(코드를 아무에게도 알려주지 마세요)."
        val result = try {
            memo.send(MemoReq(sender = loginId, recipients = listOf(loginId), content = content))
        } catch (e: ResponseStatusException) {
            // 서버에 쪽지 토큰(AMARANT_*)이 없으면 503 — 사용자에겐 한글로
            throw IllegalStateException("쪽지 발송 설정이 서버에 없습니다. 관리자에게 알려 주세요(${e.statusCode.value()})")
        }
        if (result["ok"] != true) {
            throw IllegalStateException("쪽지 발송 실패(HTTP ${result["status"]})")
        }
    }
}
