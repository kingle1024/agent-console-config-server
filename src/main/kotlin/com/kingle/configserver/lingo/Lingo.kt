package com.kingle.configserver.lingo

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Index
import jakarta.persistence.Lob
import jakarta.persistence.Table
import jakarta.persistence.UniqueConstraint
import java.time.LocalDateTime

// 회계링고 — 담당 메뉴 회계 O/X 학습(구 menu-study). 웹(Vercel)과 AI 가 이 테이블을 쓴다.
//  - 로그인 = 아마란스 로그인ID 입력 → 그 사람 쪽지로 6자리 OTP → 입력(lingo_otp) → 웹 토큰(lingo_token kind=WEB)
//  - AI 연결 = 웹에서 발급한 토큰(kind=AI) — 자기 묶음에 검수 대기(PENDING) 문제 추가만 가능
//  - 토큰·OTP 는 SHA-256 해시로만 저장한다(원문은 발급 응답에 한 번만 나간다).

// 문제 묶음 1개 = 사람 1명(set_key = 그 사람 로그인ID). 'common' 은 공통 회계 용어 묶음(관리자만 수정).
@Entity
@Table(name = "lingo_set")
class LingoSet(
    @Id
    @Column(name = "set_key", length = 60)
    var setKey: String = "",

    @Column(name = "owner_nm", length = 60)
    var ownerNm: String = "",

    @Column(length = 300)
    var subtitle: String = "",

    @Column(length = 1000)
    var note: String = "",

    // 분야 코드 → 이름 (JSON 객체, 순서 유지). 예: {"기초":"회계 기초","시스템":"시스템 흐름"}
    @Lob
    @Column(name = "cats_json", nullable = false, columnDefinition = "TEXT")
    var catsJson: String = "{}",

    // 시험 기출 묶음처럼 공통 용어 문제를 섞지 않는 묶음(null = false)
    @Column(name = "no_common")
    var noCommon: Boolean? = null,

    // 회계 흐름 문서가 없는 묶음 — 화면이 흐름 링크를 숨긴다(null = false)
    @Column(name = "no_flow")
    var noFlow: Boolean? = null,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: LocalDateTime = LocalDateTime.now(),
)

@Entity
@Table(
    name = "lingo_question",
    uniqueConstraints = [UniqueConstraint(name = "uk_lingo_question", columnNames = ["set_key", "qid"])],
    indexes = [Index(name = "idx_lingo_question_status", columnList = "set_key,status")],
)
class LingoQuestion(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,

    @Column(name = "set_key", length = 60, nullable = false)
    var setKey: String = "",

    // 묶음 안 번호(q001…) — 신고·학습 기록(브라우저 localStorage)이 이 번호를 기억한다.
    @Column(length = 20, nullable = false)
    var qid: String = "",

    @Column(length = 20, nullable = false)
    var cat: String = "",

    @Column(name = "question", length = 1000, nullable = false)
    var question: String = "",

    // 정답 O = true, X = false (O/X 문제만 쓴다)
    @Column(nullable = false)
    var answer: Boolean = true,

    // 객관식: 보기 문장 JSON 배열 + 정답 번호(1부터). 둘 다 null 이면 객관식이 아니다.
    @Lob
    @Column(name = "choices_json", columnDefinition = "TEXT")
    var choicesJson: String? = null,

    @Column(name = "answer_no")
    var answerNo: Int? = null,

    // 주관식: 정답으로 인정하는 답 JSON 배열. null 이면 주관식이 아니다.
    @Lob
    @Column(name = "answers_json", columnDefinition = "TEXT")
    var answersJson: String? = null,

    // 출처(예: 회계 1급 117회 6번), 보기 상자 글, 문제 그림(data:image/… URL) — 모두 선택
    @Column(name = "src", length = 100)
    var src: String? = null,

    @Column(name = "box_text", length = 1500)
    var boxText: String? = null,

    @Lob
    @Column(name = "img_data", columnDefinition = "LONGTEXT")
    var imgData: String? = null,

    @Column(name = "explanation", length = 3000, nullable = false)
    var explanation: String = "",

    // 분개 예시(선택)
    @Column(name = "journal", length = 1000, nullable = false)
    var journal: String = "",

    // APPROVED = 퀴즈에 나옴 / PENDING = AI 가 넣고 검수 대기 / REJECTED = 검수에서 반려
    @Column(length = 20, nullable = false)
    var status: String = LingoStatus.APPROVED,

    // MANUAL(화면에서 입력) / AI(AI 토큰으로 추가) / IMPORT(menu-study 이관)
    @Column(length = 20, nullable = false)
    var source: String = "MANUAL",

    @Column(name = "created_by", length = 100)
    var createdBy: String? = null,

    @Column(name = "reviewed_by", length = 100)
    var reviewedBy: String? = null,

    @Column(name = "created_at", nullable = false)
    var createdAt: LocalDateTime = LocalDateTime.now(),

    @Column(name = "updated_at", nullable = false)
    var updatedAt: LocalDateTime = LocalDateTime.now(),
)

@Entity
@Table(name = "lingo_report", indexes = [Index(name = "idx_lingo_report_set", columnList = "set_key,status")])
class LingoReport(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,

    @Column(name = "set_key", length = 60, nullable = false)
    var setKey: String = "",

    @Column(length = 20, nullable = false)
    var qid: String = "",

    @Column(length = 40, nullable = false)
    var reason: String = "",

    @Column(name = "comment_text", length = 1000, nullable = false)
    var comment: String = "",

    // 신고 당시 문제(JSON) — 그 뒤 문제가 고쳐졌는지 관리 화면이 비교한다.
    @Lob
    @Column(name = "snapshot_json", nullable = false, columnDefinition = "TEXT")
    var snapshotJson: String = "{}",

    @Column(name = "reporter_id", length = 100)
    var reporterId: String? = null,

    // open / done / rejected
    @Column(length = 20, nullable = false)
    var status: String = "open",

    @Column(name = "memo", length = 500, nullable = false)
    var memo: String = "",

    @Column(name = "handled_by", length = 100)
    var handledBy: String? = null,

    @Column(name = "created_at", nullable = false)
    var createdAt: LocalDateTime = LocalDateTime.now(),

    @Column(name = "handled_at")
    var handledAt: LocalDateTime? = null,
)

// 묶음에 매이지 않은 문서 — 'glossary'(용어 사전 JSON 배열), 'flow:<set_key>'(회계 흐름 HTML).
// 로그인 전엔 아무 데이터도 보이지 않게, 정적 사이트(Vercel)가 아니라 여기서 내려준다.
@Entity
@Table(name = "lingo_doc")
class LingoDoc(
    @Id
    @Column(name = "doc_key", length = 80)
    var docKey: String = "",

    @Lob
    @Column(nullable = false, columnDefinition = "LONGTEXT")
    var body: String = "",

    @Column(name = "updated_at", nullable = false)
    var updatedAt: LocalDateTime = LocalDateTime.now(),
)

// 묶음 주인이 아닌데 들어와야 하는 사람(보기 전용 등). 묶음 주인·LINGO_ADMINS 는 여기 없어도 로그인된다.
@Entity
@Table(name = "lingo_member")
class LingoMember(
    @Id
    @Column(name = "login_id", length = 100)
    var loginId: String = "",

    @Column(length = 60)
    var name: String = "",

    // USER / ADMIN
    @Column(length = 20, nullable = false)
    var role: String = "USER",

    @Column(name = "created_at", nullable = false)
    var createdAt: LocalDateTime = LocalDateTime.now(),
)

@Entity
@Table(name = "lingo_otp", indexes = [Index(name = "idx_lingo_otp_login", columnList = "login_id,created_at")])
class LingoOtp(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,

    @Column(name = "login_id", length = 100, nullable = false)
    var loginId: String = "",

    @Column(name = "code_hash", length = 64, nullable = false)
    var codeHash: String = "",

    @Column(nullable = false)
    var attempts: Int = 0,

    @Column(name = "created_at", nullable = false)
    var createdAt: LocalDateTime = LocalDateTime.now(),

    @Column(name = "expires_at", nullable = false)
    var expiresAt: LocalDateTime = LocalDateTime.now(),

    @Column(name = "used_at")
    var usedAt: LocalDateTime? = null,
)

@Entity
@Table(name = "lingo_token", indexes = [Index(name = "idx_lingo_token_login", columnList = "login_id")])
class LingoToken(
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    var id: Long? = null,

    @Column(name = "token_hash", length = 64, nullable = false, unique = true)
    var tokenHash: String = "",

    @Column(name = "login_id", length = 100, nullable = false)
    var loginId: String = "",

    // WEB(웹 로그인 세션) / AI(AI 연결 — 자기 묶음 문제 추가 전용)
    @Column(length = 10, nullable = false)
    var kind: String = LingoTokenKind.WEB,

    @Column(length = 100, nullable = false)
    var label: String = "",

    @Column(name = "created_at", nullable = false)
    var createdAt: LocalDateTime = LocalDateTime.now(),

    @Column(name = "expires_at", nullable = false)
    var expiresAt: LocalDateTime = LocalDateTime.now(),

    @Column(name = "last_used_at")
    var lastUsedAt: LocalDateTime? = null,

    @Column(name = "revoked_at")
    var revokedAt: LocalDateTime? = null,
)

object LingoStatus {
    const val APPROVED = "APPROVED"
    const val PENDING = "PENDING"
    const val REJECTED = "REJECTED"
}

object LingoTokenKind {
    const val WEB = "WEB"
    const val AI = "AI"
}
