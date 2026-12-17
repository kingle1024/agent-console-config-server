package com.kingle.configserver.lingo

import org.springframework.data.jpa.repository.JpaRepository
import java.time.LocalDateTime

interface LingoSetRepository : JpaRepository<LingoSet, String> {
    fun findAllByOrderBySetKeyAsc(): List<LingoSet>
}

interface LingoQuestionRepository : JpaRepository<LingoQuestion, Long> {
    fun findBySetKeyOrderByIdAsc(setKey: String): List<LingoQuestion>
    fun findBySetKeyAndStatusOrderByIdAsc(setKey: String, status: String): List<LingoQuestion>
    fun findBySetKeyAndQid(setKey: String, qid: String): LingoQuestion?
    fun countBySetKeyAndStatus(setKey: String, status: String): Long
}

interface LingoReportRepository : JpaRepository<LingoReport, Long> {
    fun findAllByOrderByIdDesc(): List<LingoReport>
    fun findBySetKeyOrderByIdDesc(setKey: String): List<LingoReport>
}

interface LingoDocRepository : JpaRepository<LingoDoc, String>

interface LingoMemberRepository : JpaRepository<LingoMember, String> {
    fun findAllByOrderByLoginIdAsc(): List<LingoMember>
}

interface LingoOtpRepository : JpaRepository<LingoOtp, Long> {
    fun findFirstByLoginIdOrderByIdDesc(loginId: String): LingoOtp?
    fun countByLoginIdAndCreatedAtAfter(loginId: String, after: LocalDateTime): Long
}

interface LingoTokenRepository : JpaRepository<LingoToken, Long> {
    fun findByTokenHash(tokenHash: String): LingoToken?
    fun findByLoginIdAndKindOrderByIdDesc(loginId: String, kind: String): List<LingoToken>
}
