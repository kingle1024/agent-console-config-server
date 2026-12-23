package com.kingle.configserver.lingo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LingoRulesTest {
    private val cats = setOf("기초", "IFRS")

    @Test
    fun `로그인ID 는 소문자로 다듬고 형식이 틀리면 거절`() {
        assertEquals("78alswo", LingoRules.normalizeLoginId(" 78ALSWO "))
        assertNull(LingoRules.normalizeLoginId(""))
        assertNull(LingoRules.normalizeLoginId("홍길동"))
        assertNull(LingoRules.normalizeLoginId("a b"))
    }

    @Test
    fun `정상 문제는 다듬어서 통과`() {
        val result = LingoRules.cleanQuestion(QuestionInput("기초", "  문장 ", false, " 설명 ", null), cats)
        assertEquals(CleanQuestion("기초", "문장", false, "설명", ""), result.question)
        assertNull(result.error)
    }

    @Test
    fun `빈 문장·빈 설명·정답 없음·없는 분야는 사유와 함께 거절`() {
        assertEquals("문제 문장(q)은 비울 수 없습니다", LingoRules.cleanQuestion(QuestionInput("기초", " ", true, "설명"), cats).error)
        assertEquals("설명(exp)은 비울 수 없습니다", LingoRules.cleanQuestion(QuestionInput("기초", "문장", true, ""), cats).error)
        assertEquals("정답(a)은 true(O) 또는 false(X) 여야 합니다", LingoRules.cleanQuestion(QuestionInput("기초", "문장", null, "설명"), cats).error)
        val badCat = LingoRules.cleanQuestion(QuestionInput("세무", "문장", true, "설명"), cats)
        assertNull(badCat.question)
        assertTrue(badCat.error!!.contains("기초, IFRS"))
    }

    @Test
    fun `길이 상한을 넘으면 거절`() {
        assertNotNull(LingoRules.cleanQuestion(QuestionInput("기초", "가".repeat(MAX_Q + 1), true, "설명"), cats).error)
        assertNotNull(LingoRules.cleanQuestion(QuestionInput("기초", "문장", true, "가".repeat(MAX_EXP + 1)), cats).error)
        assertNotNull(LingoRules.cleanQuestion(QuestionInput("기초", "문장", true, "설명", "가".repeat(MAX_JE + 1)), cats).error)
    }

    @Test
    fun `다음 번호는 묶음별 접두어 기준 최대값 + 1`() {
        assertEquals("q001", LingoRules.nextQid("alice", emptyList()))
        assertEquals("q051", LingoRules.nextQid("alice", listOf("q001", "q050", "c099", "qx")))
        assertEquals("c049", LingoRules.nextQid(COMMON_SET, listOf("c048", "q100")))
    }

    @Test
    fun `관리 권한은 자기 묶음만, 공통은 관리자만`() {
        assertTrue(LingoRules.canManage("alice", false, "alice"))
        assertFalse(LingoRules.canManage("alice", false, "bob"))
        assertFalse(LingoRules.canManage(COMMON_SET, false, COMMON_SET))
        assertTrue(LingoRules.canManage("boss", true, "bob"))
        assertTrue(LingoRules.canManage("boss", true, COMMON_SET))
    }

    @Test
    fun `같은 문장 판정은 공백·문장부호 무시`() {
        assertEquals(LingoRules.sameTextKey("차) 외상매입금 / 대) 보통예금."), LingoRules.sameTextKey("차)외상매입금/대)보통예금"))
        assertTrue(LingoRules.sameTextKey("미지급금") != LingoRules.sameTextKey("미수금"))
    }

    @Test
    fun `AI 토큰 기한은 1~90일로 자르고 기본 30일`() {
        assertEquals(30, LingoRules.aiTokenDays(null))
        assertEquals(1, LingoRules.aiTokenDays(0))
        assertEquals(90, LingoRules.aiTokenDays(365))
    }

    @Test
    fun `토큰은 종류별 접두어, OTP 는 6자리 숫자`() {
        assertTrue(LingoRules.newToken(LingoTokenKind.AI).startsWith("lgai_"))
        assertTrue(LingoRules.newToken(LingoTokenKind.WEB).startsWith("lgweb_"))
        repeat(50) { assertTrue(Regex("^\\d{6}$").matches(LingoRules.newOtpCode())) }
        assertEquals(64, LingoRules.sha256Hex("x").length)
    }

    @Test
    fun `객관식은 보기와 정답 번호, 번호가 범위를 벗어나면 거절`() {
        val ok = LingoRules.cleanQuestion(QuestionInput("기초", "문장", 2, "설명", null, listOf(" 가 ", "나", "다")), cats).question!!
        assertEquals(listOf("가", "나", "다"), ok.choices)
        assertEquals(2, ok.answerNo)
        assertNull(ok.answers)
        assertEquals(3, LingoRules.cleanQuestion(QuestionInput("기초", "문장", "3", "설명", null, listOf("가", "나", "다")), cats).question!!.answerNo, "숫자 문자열도 번호로")
        assertEquals("객관식 정답(a)은 1~3 사이 번호여야 합니다", LingoRules.cleanQuestion(QuestionInput("기초", "문장", 4, "설명", null, listOf("가", "나", "다")), cats).error)
        assertEquals("객관식 정답(a)은 1~3 사이 번호여야 합니다", LingoRules.cleanQuestion(QuestionInput("기초", "문장", true, "설명", null, listOf("가", "나", "다")), cats).error)
        assertEquals("객관식 보기(choices)는 2~6개여야 합니다", LingoRules.cleanQuestion(QuestionInput("기초", "문장", 1, "설명", null, listOf("가")), cats).error)
    }

    @Test
    fun `주관식은 인정 답 목록, 비면 거절`() {
        val ok = LingoRules.cleanQuestion(QuestionInput("기초", "문장", null, "설명", null, answers = listOf("계속기업", " ")), cats).question!!
        assertEquals(listOf("계속기업"), ok.answers)
        assertNull(ok.choices)
        assertEquals("주관식 인정 답(answers)은 1~10개여야 합니다", LingoRules.cleanQuestion(QuestionInput("기초", "문장", null, "설명", null, answers = listOf()), cats).error)
    }

    @Test
    fun `출처, 보기 상자, 그림은 선택이고 그림은 data 주소만`() {
        val ok = LingoRules.cleanQuestion(QuestionInput("기초", "문장", true, "설명", null, src = " 1급 1번 ", box = "상자", img = "data:image/jpeg;base64,AA"), cats).question!!
        assertEquals("1급 1번", ok.src)
        assertEquals("상자", ok.box)
        assertEquals("data:image/jpeg;base64,AA", ok.img)
        assertEquals("그림(img)은 data:image/ 로 시작하는 주소여야 합니다", LingoRules.cleanQuestion(QuestionInput("기초", "문장", true, "설명", img = "https://x/y.png"), cats).error)
        assertNotNull(LingoRules.cleanQuestion(QuestionInput("기초", "문장", true, "설명", box = "가".repeat(MAX_BOX + 1)), cats).error)
    }

    @Test
    fun `OX 는 종전대로 a 가 불리언이 아니면 거절`() {
        assertEquals("정답(a)은 true(O) 또는 false(X) 여야 합니다", LingoRules.cleanQuestion(QuestionInput("기초", "문장", 1, "설명"), cats).error)
        assertEquals(CleanQuestion("기초", "문장", true, "설명", ""), LingoRules.cleanQuestion(QuestionInput("기초", "문장", true, "설명"), cats).question)
    }
}
