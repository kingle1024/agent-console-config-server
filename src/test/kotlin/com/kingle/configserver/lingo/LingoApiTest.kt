package com.kingle.configserver.lingo

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.core.env.Environment
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private fun JsonNode.items(): List<JsonNode> = (0 until size()).map { get(it) }

// 쪽지 대신 코드를 붙잡아 두는 가짜 발송기
class CapturingOtpSender : LingoOtpSender {
    val codes = mutableMapOf<String, String>()
    override fun send(loginId: String, code: String) {
        codes[loginId] = code
    }
}

@TestConfiguration
class LingoTestConfig {
    @Bean
    @Primary
    fun capturingOtpSender() = CapturingOtpSender()
}

/**
 * 회계링고 API 를 실제 서버(무작위 포트)·H2(MariaDB 모드)로 띄워 HTTP 로 끝까지 호출한다.
 * 이관 → OTP 로그인 → 퀴즈 → AI 토큰으로 추가 → 검수 → 신고 → 권한 경계 → 폐기 순서.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = [com.kingle.configserver.AgentConsoleConfigServerApplication::class, LingoTestConfig::class],
    properties = [
        "spring.datasource.url=jdbc:h2:mem:lingo;MODE=MariaDB;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "reports.api-key=test-key",
        "lingo.admins=boss,carol,dave",
        "lingo.web-origins=https://lingo.example.com",
    ],
)
class LingoApiTest {
    @Autowired lateinit var env: Environment
    @Autowired lateinit var sender: CapturingOtpSender
    @Autowired lateinit var mapper: ObjectMapper

    private val http = HttpClient.newHttpClient()

    private data class Res(val status: Int, val body: JsonNode, val headers: Map<String, List<String>>)

    private fun call(method: String, path: String, body: Any? = null, token: String? = null, headers: Map<String, String> = emptyMap()): Res {
        val port = env.getProperty("local.server.port")
        val builder = HttpRequest.newBuilder(URI.create("http://localhost:$port$path"))
            .header("Content-Type", "application/json")
            .method(method, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
        token?.let { builder.header("Authorization", "Bearer $it") }
        headers.forEach { (k, v) -> builder.header(k, v) }
        val res = http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
        val json: JsonNode = runCatching { mapper.readTree(res.body().ifBlank { "{}" }) }.getOrElse { mapper.createObjectNode().put("text", res.body()) }
        return Res(res.statusCode(), json, res.headers().map())
    }

    private fun q(id: String, cat: String, text: String, a: Boolean) = mapOf("id" to id, "cat" to cat, "q" to text, "a" to a, "exp" to "설명 $id", "je" to "")

    private fun importSample() {
        val body = mapOf(
            "sets" to listOf(
                mapOf("set" to "alice", "owner" to "앨리스", "subtitle" to "자금", "cats" to mapOf("기초" to "회계 기초"), "questions" to listOf(q("q001", "기초", "앨리스 문제 1", true))),
                mapOf("set" to "bob", "owner" to "밥", "subtitle" to "세무", "cats" to mapOf("세무" to "세무"), "questions" to listOf(q("q001", "세무", "밥 문제 1", false))),
                mapOf("set" to "common", "owner" to "공통", "subtitle" to "용어", "cats" to mapOf("용어" to "회계 용어"), "questions" to listOf(q("c001", "용어", "공통 문제 1", true))),
            ),
            "docs" to mapOf("glossary" to "[{\"id\":\"g001\"}]", "flow:alice" to "<h1>흐름</h1>"),
        )
        assertEquals(401, call("POST", "/api/lingo/admin/import", body).status, "키 없이 이관 불가")
        val ok = call("POST", "/api/lingo/admin/import", body, headers = mapOf("X-Api-Key" to "test-key"))
        assertEquals(200, ok.status)
        assertEquals(3, ok.body["questions"].asInt())
        // 두 번 돌려도 같은 결과(중복 생성 없음)
        call("POST", "/api/lingo/admin/import", body, headers = mapOf("X-Api-Key" to "test-key"))
    }

    private fun login(loginId: String): String {
        assertEquals(200, call("POST", "/api/lingo/auth/otp", mapOf("loginId" to loginId)).status)
        val code = sender.codes.getValue(loginId)
        val res = call("POST", "/api/lingo/auth/verify", mapOf("loginId" to loginId, "code" to code))
        assertEquals(200, res.status, res.body.toString())
        return res.body["token"].asString()
    }

    @Test
    fun `이관부터 AI 추가·검수·신고·폐기까지`() {
        importSample()

        // ── 로그인: 등록 안 된 계정은 코드 자체를 안 보낸다
        assertEquals(403, call("POST", "/api/lingo/auth/otp", mapOf("loginId" to "stranger")).status)
        assertFalse(sender.codes.containsKey("stranger"))
        assertEquals(403, call("POST", "/api/lingo/auth/otp", mapOf("loginId" to "common")).status, "공통 묶음은 계정이 아니다")

        // 틀린 코드는 남은 기회 안내, 1분 안 재요청은 막힘, 맞는 코드는 한 번만
        assertEquals(200, call("POST", "/api/lingo/auth/otp", mapOf("loginId" to "Alice@douzone.com")).status, "메일 주소·대문자로 넣어도 아이디만")
        assertEquals(429, call("POST", "/api/lingo/auth/otp", mapOf("loginId" to "alice")).status)
        val wrong = call("POST", "/api/lingo/auth/verify", mapOf("loginId" to "alice", "code" to ("000000".takeIf { it != sender.codes["alice"] } ?: "111111")))
        assertEquals(401, wrong.status)
        assertTrue(wrong.body["error"].asString().contains("남은 기회 4번"), wrong.body.toString())
        val code = sender.codes.getValue("alice")
        val verified = call("POST", "/api/lingo/auth/verify", mapOf("loginId" to "alice", "code" to code))
        assertEquals(200, verified.status)
        val alice = verified.body["token"].asString()
        assertEquals("앨리스", verified.body["me"]["name"].asString())
        assertEquals(401, call("POST", "/api/lingo/auth/verify", mapOf("loginId" to "alice", "code" to code)).status, "같은 코드 재사용 불가")

        // ── 보기·신고는 로그인 없이, 추가·관리는 로그인 필수
        assertEquals(200, call("GET", "/api/lingo/sets").status)
        assertEquals(2, call("GET", "/api/lingo/sets/alice").body["questions"].size())
        assertEquals(200, call("GET", "/api/lingo/docs/glossary").status)
        assertEquals(401, call("GET", "/api/lingo/manage/sets").status)
        assertEquals(401, call("PUT", "/api/lingo/manage/sets/alice/questions/new", mapOf("cat" to "기초", "q" to "x", "a" to true, "exp" to "y")).status)
        assertEquals(401, call("POST", "/api/lingo/ai/questions", mapOf("questions" to emptyList<Any>())).status)
        assertEquals(401, call("POST", "/api/lingo/tokens", mapOf("label" to "x")).status)
        assertEquals(401, call("GET", "/api/lingo/manage/sets", token = "lgweb_forged").status)

        // ── 퀴즈: 공통 + 내 승인 문제
        val quiz = call("GET", "/api/lingo/sets/alice", token = alice).body
        assertEquals(listOf("c001", "q001"), quiz["questions"].items().map { it["id"].asString() })
        assertEquals("회계 용어", quiz["cats"]["용어"].asString())
        assertEquals("<h1>흐름</h1>", call("GET", "/api/lingo/docs/flow/alice", token = alice).body["html"].asString())

        // ── AI 토큰 발급 → 그 토큰은 AI API 만
        val issued = call("POST", "/api/lingo/tokens", mapOf("label" to "Claude", "days" to 7), token = alice).body
        val ai = issued["token"].asString()
        assertTrue(ai.startsWith("lgai_"))
        assertEquals(403, call("GET", "/api/lingo/manage/sets", token = ai).status)
        assertEquals(403, call("POST", "/api/lingo/tokens", mapOf("label" to "x"), token = ai).status)
        assertEquals("alice", call("GET", "/api/lingo/ai/guide", token = ai).body["set"].asString())

        val added = call(
            "POST", "/api/lingo/ai/questions",
            mapOf(
                "questions" to listOf(
                    mapOf("cat" to "기초", "q" to "새 문제 A", "a" to false, "exp" to "왜냐하면"),
                    mapOf("cat" to "세무", "q" to "분야 틀림", "a" to true, "exp" to "설명"),
                    mapOf("cat" to "기초", "q" to "앨리스  문제 1.", "a" to true, "exp" to "중복"),
                    mapOf("cat" to "기초", "q" to "새 문제 A", "a" to true, "exp" to "같은 요청 안 중복"),
                )
            ),
            token = ai,
        ).body
        assertEquals(1, added["added"].asInt(), added.toString())
        assertEquals(3, added["rejected"].asInt())
        assertEquals("q002", added["results"][0]["id"].asString())
        assertTrue(added["results"][1]["error"].asString().contains("분야"))
        assertTrue(added["results"][2]["error"].asString().contains("같은 문장"))

        // 검수 대기는 퀴즈에 안 나오고, 관리 화면엔 나온다 → 승인하면 퀴즈에 나온다
        assertEquals(2, call("GET", "/api/lingo/sets/alice", token = alice).body["questions"].size())
        val manage = call("GET", "/api/lingo/manage/sets/alice", token = alice).body
        assertEquals("PENDING", manage["questions"].first { it["id"].asString() == "q002" }["status"].asString())
        assertEquals("AI", manage["questions"].first { it["id"].asString() == "q002" }["source"].asString())
        assertEquals(200, call("POST", "/api/lingo/manage/sets/alice/questions/q002/review", mapOf("status" to "APPROVED"), token = alice).status)
        assertEquals(3, call("GET", "/api/lingo/sets/alice", token = alice).body["questions"].size())

        // ── 화면에서 새 문제 저장(바로 승인) · 수정 · 삭제
        val saved = call("PUT", "/api/lingo/manage/sets/alice/questions/new", mapOf("cat" to "기초", "q" to "손으로 넣은 문제", "a" to true, "exp" to "설명"), token = alice).body
        assertEquals("q003", saved["id"].asString())
        assertEquals("APPROVED", saved["status"].asString())
        assertEquals(400, call("PUT", "/api/lingo/manage/sets/alice/questions/q003", mapOf("cat" to "없는분야", "q" to "x", "a" to true, "exp" to "y"), token = alice).status)
        assertEquals(200, call("DELETE", "/api/lingo/manage/sets/alice/questions/q003", token = alice).status)
        assertEquals(404, call("DELETE", "/api/lingo/manage/sets/alice/questions/q003", token = alice).status)

        // ── 권한 경계: 남의 묶음·공통 묶음은 못 고친다, 관리자는 된다
        val bob = login("bob")
        assertEquals(403, call("GET", "/api/lingo/manage/sets/alice", token = bob).status)
        assertEquals(403, call("PUT", "/api/lingo/manage/sets/common/questions/new", mapOf("cat" to "용어", "q" to "x", "a" to true, "exp" to "y"), token = alice).status)
        assertEquals(listOf("bob"), call("GET", "/api/lingo/manage/sets", token = bob).body.items().map { it["set"].asString() })
        val boss = login("boss")
        assertTrue(call("GET", "/api/lingo/me", token = boss).body["admin"].asBoolean())
        assertEquals(200, call("GET", "/api/lingo/manage/sets/alice", token = boss).status)
        assertEquals("c002", call("PUT", "/api/lingo/manage/sets/common/questions/new", mapOf("cat" to "용어", "q" to "공통 2", "a" to true, "exp" to "y"), token = boss).body["id"].asString())
        assertEquals(403, call("GET", "/api/lingo/admin/members", token = alice).status)

        // ── 신고: 앨리스 퀴즈에서 공통 문제 신고 → 공통 묶음으로 저장, 주인은 자기 묶음 신고만 본다
        assertEquals(200, call("POST", "/api/lingo/reports", mapOf("set" to "alice", "id" to "c001", "reason" to "정답이 틀렸어요"), token = alice).status)
        assertEquals(200, call("POST", "/api/lingo/reports", mapOf("set" to "alice", "id" to "q001", "reason" to "기타", "comment" to "애매"), token = bob).status)
        assertEquals(400, call("POST", "/api/lingo/reports", mapOf("set" to "alice", "id" to "q999"), token = alice).status)
        // 로그인 없이 낸 신고는 신고자 없이 저장
        assertEquals(200, call("POST", "/api/lingo/reports", mapOf("set" to "bob", "id" to "q001", "reason" to "기타")).status)
        val aliceReports = call("GET", "/api/lingo/manage/reports", token = alice).body
        assertEquals(listOf("alice/q001"), aliceReports.items().map { it["set"].asString() + "/" + it["id"].asString() })
        assertEquals("bob", aliceReports[0]["reporter"].asString())
        val bossReports = call("GET", "/api/lingo/manage/reports", token = boss).body.items()
        assertEquals(3, bossReports.size)
        assertTrue(bossReports.first { it["set"].asString() == "bob" }["reporter"].isNull)
        val commonReport = call("GET", "/api/lingo/manage/reports", token = boss).body.first { it["set"].asString() == "common" }["no"].asLong()
        assertEquals(403, call("POST", "/api/lingo/manage/reports/$commonReport", mapOf("status" to "done"), token = alice).status)
        val handled = call("POST", "/api/lingo/manage/reports/$commonReport", mapOf("status" to "done", "memo" to "고침"), token = boss).body
        assertEquals("done", handled["status"].asString())
        assertEquals("boss", handled["handledBy"].asString())

        // ── AI 토큰 폐기 → 바로 막힘, 다른 사람 토큰은 못 지운다
        val tokenId = call("GET", "/api/lingo/tokens", token = alice).body[0]["id"].asLong()
        assertEquals(404, call("DELETE", "/api/lingo/tokens/$tokenId", token = bob).status)
        assertEquals(200, call("DELETE", "/api/lingo/tokens/$tokenId", token = alice).status)
        assertEquals(401, call("GET", "/api/lingo/ai/guide", token = ai).status)
        assertFalse(call("GET", "/api/lingo/tokens", token = alice).body[0]["active"].asBoolean())

        // ── 로그아웃하면 그 웹 토큰도 끝
        assertEquals(200, call("POST", "/api/lingo/auth/logout", token = bob).status)
        assertEquals(401, call("GET", "/api/lingo/me", token = bob).status)
    }

    @Test
    fun `웹 출처만 CORS 허용`() {
        val allowed = call("OPTIONS", "/api/lingo/sets", headers = mapOf("Origin" to "https://lingo.example.com", "Access-Control-Request-Method" to "GET"))
        assertEquals(listOf("https://lingo.example.com"), allowed.headers["access-control-allow-origin"])
        val denied = call("OPTIONS", "/api/lingo/sets", headers = mapOf("Origin" to "https://evil.example.com", "Access-Control-Request-Method" to "GET"))
        assertEquals(403, denied.status)
        assertEquals(null, denied.headers["access-control-allow-origin"])
    }

    @Test
    fun `OTP 는 5번 틀리면 폐기`() {
        importSample()
        // 같은 서버(같은 DB)를 쓰는 다른 테스트와 겹치지 않게 이 테스트 전용 관리자 계정으로
        assertEquals(200, call("POST", "/api/lingo/auth/otp", mapOf("loginId" to "carol")).status)
        val code = sender.codes.getValue("carol")
        val bad = if (code == "123456") "654321" else "123456"
        repeat(5) { call("POST", "/api/lingo/auth/verify", mapOf("loginId" to "carol", "code" to bad)) }
        assertEquals(401, call("POST", "/api/lingo/auth/verify", mapOf("loginId" to "carol", "code" to code)).status, "5번 틀린 뒤엔 맞는 코드도 거절")
    }

    @Test
    fun `기출 묶음 - 객관식, 주관식 이관과 공통 문제 제외, 관리 저장 때 보기 보존`() {
        importSample()
        val choice = mapOf("id" to "g1-01", "cat" to "재무", "src" to "1급 1번", "q" to "객관식 문제", "box" to "보기 상자", "choices" to listOf("가", "나", "다", "라"), "a" to 3, "exp" to "다가 맞다", "je" to "")
        val text = mapOf("id" to "g1-02", "cat" to "재무", "q" to "주관식 문제", "answers" to listOf("계속기업", "계속기업의 가정"), "exp" to "계속기업", "je" to "", "img" to "data:image/png;base64,AAAA")
        val ox = q("g1-03", "재무", "O/X 문제", false)
        val badNumber = choice + mapOf("id" to "g1-04", "a" to 9)
        val exam = mapOf("set" to "exam", "owner" to "기출", "subtitle" to "시험", "cats" to mapOf("재무" to "재무회계"), "noCommon" to true, "noFlow" to true, "questions" to listOf(choice, text, ox, badNumber))
        val imported = call("POST", "/api/lingo/admin/import", mapOf("sets" to listOf(exam)), headers = mapOf("X-Api-Key" to "test-key"))
        assertEquals(200, imported.status, imported.body.toString())
        assertEquals(3, imported.body["questions"].asInt())
        assertTrue(imported.body["skipped"][0].asString().contains("1~4 사이 번호"), imported.body.toString())

        // 퀴즈: 공통 문제 없이 3문제, 종류별 정답 칸
        val quiz = call("GET", "/api/lingo/sets/exam").body
        assertEquals(listOf("g1-01", "g1-02", "g1-03"), quiz["questions"].items().map { it["id"].asString() })
        assertTrue(quiz["noCommon"].asBoolean())
        assertTrue(quiz["noFlow"].asBoolean())
        val summaries = call("GET", "/api/lingo/sets").body.items()
        assertTrue(summaries.first { it["set"].asString() == "exam" }["noFlow"].asBoolean(), "목록에도 흐름 없음 표시")
        assertFalse(summaries.first { it["set"].asString() == "alice" }.has("noFlow"))
        val (c, t, o) = quiz["questions"].items()
        assertEquals(3, c["a"].asInt())
        assertEquals(listOf("가", "나", "다", "라"), c["choices"].items().map { it.asString() })
        assertEquals("보기 상자", c["box"].asString())
        assertEquals("1급 1번", c["src"].asString())
        assertFalse(t.has("a"), "주관식은 a 없음")
        assertEquals("계속기업의 가정", t["answers"][1].asString())
        assertEquals("data:image/png;base64,AAAA", t["img"].asString())
        assertFalse(o["a"].asBoolean())
        assertFalse(o.has("choices"), "O/X 는 보기 칸 없음")

        // 기존 사람 묶음은 그대로 공통 문제가 섞이고 flag 칸이 없다
        val alice = call("GET", "/api/lingo/sets/alice").body
        assertTrue(alice["questions"].items().any { it["id"].asString() == "c001" })
        assertFalse(alice.has("noCommon"))

        // 관리 화면처럼 O/X 칸만 보내도 보기, 정답 번호, 인정 답, 출처, 그림이 남는다
        val dave = login("dave")
        val edited = call("PUT", "/api/lingo/manage/sets/exam/questions/g1-01", mapOf("cat" to "재무", "q" to "고친 문제", "a" to true, "exp" to "고친 설명"), dave)
        assertEquals(200, edited.status, edited.body.toString())
        assertEquals(3, edited.body["a"].asInt())
        assertEquals(4, edited.body["choices"].size())
        assertEquals("1급 1번", edited.body["src"].asString())
        val editedText = call("PUT", "/api/lingo/manage/sets/exam/questions/g1-02", mapOf("cat" to "재무", "q" to "주관식", "a" to false, "exp" to "설명"), dave)
        assertEquals("계속기업", editedText.body["answers"][0].asString())
        assertEquals("data:image/png;base64,AAAA", editedText.body["img"].asString())
        // 보기를 함께 보내면 바꾼 보기, 번호로 저장
        val changed = call("PUT", "/api/lingo/manage/sets/exam/questions/g1-01", mapOf("cat" to "재무", "q" to "고친 문제", "choices" to listOf("A", "B"), "a" to 2, "exp" to "설명"), dave)
        assertEquals(2, changed.body["a"].asInt())
        assertEquals(listOf("A", "B"), changed.body["choices"].items().map { it.asString() })
    }
}
