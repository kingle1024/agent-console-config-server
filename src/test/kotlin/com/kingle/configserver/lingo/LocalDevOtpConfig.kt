package com.kingle.configserver.lingo

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Primary
import java.io.File

/**
 * 로컬 화면 확인(gradlew bootTestRun --args=--lingo.dev-otp-file=경로)용 — 쪽지 대신 파일에 코드를 남긴다.
 * 테스트 소스라 배포 jar 에는 들어가지 않고, 설정값이 없으면(단위·통합 테스트 포함) 켜지지 않는다.
 */
@Configuration
@ConditionalOnProperty("lingo.dev-otp-file")
class LocalDevOtpConfig {
    @Bean
    @Primary
    fun fileOtpSender(@org.springframework.beans.factory.annotation.Value("\${lingo.dev-otp-file}") path: String): LingoOtpSender =
        LingoOtpSender { loginId, code -> File(path).appendText("$loginId $code\n") }
}
