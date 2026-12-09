package com.company.streamdeckkiosk.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** DLP 검사(원문·정규화·끼워넣기 우회) 단위 테스트. */
class DlpGuardTest {

    private val settings = AiSettings()

    private fun blocked(text: String): Boolean = DlpGuard.inspect(text, settings).isNotEmpty()

    private fun rules(text: String): List<String> =
        DlpGuard.inspect(text, settings).map { it.ruleName }

    // 1) 원문 검사
    @Test
    fun plainKeywordIsBlocked() {
        assertTrue(blocked("오늘 대외비 자료 봤어"))
        assertTrue(blocked("기밀 문서"))
        assertTrue(blocked("극비"))
    }

    @Test
    fun plainPhoneNumberIsBlocked() {
        assertTrue(blocked("연락처 010-1234-5678 입니다"))
    }

    // 2) 정규화(전각/공백·구두점 제거)
    @Test
    fun spacedKeywordIsBlocked() {
        assertTrue(blocked("대 외 비"))
    }

    @Test
    fun punctuatedKeywordIsBlocked() {
        assertTrue(blocked("대.외.비"))
        assertTrue(blocked("대·외·비"))
    }

    @Test
    fun fullWidthNumbersAreBlocked() {
        assertTrue(blocked("900101-1234567"))
        assertTrue(blocked("９００１０１-１２３４５６７"))
    }

    @Test
    fun spacedPhoneNumberIsBlocked() {
        assertTrue(blocked("010 1234 5678"))
        assertTrue(blocked("010.1234.5678"))
        assertTrue(blocked("010 1234 5678 로 연락"))
    }

    @Test
    fun residentNumberWithSpaceIsBlocked() {
        assertTrue(blocked("900101 1234567"))
    }

    @Test
    fun zeroWidthCharactersAreIgnored() {
        assertTrue(blocked("대\u200B외\u200C비"))
        assertTrue(blocked("\uFEFF대외비"))
        assertTrue(blocked("대\u3000외\u3000비"))
    }

    // 3) 글자 사이 끼워넣기 우회
    @Test
    fun insertedCharacterIsBlocked() {
        assertTrue(blocked("대O외O비"))
        assertTrue(blocked("안O녕 대외비"))
        assertTrue(blocked("기1밀"))
        assertTrue(blocked("대-외-비"))
    }

    @Test
    fun insertedCharacterWithPunctuationIsBlocked() {
        assertTrue(blocked("대.*외.*비"))
        assertTrue(blocked("대_외_비"))
    }

    @Test
    fun matchNamesAreRuleNames() {
        assertTrue(rules("010-1234-5678").contains("휴대폰번호"))
        assertTrue(rules("900101-1234567").contains("주민등록번호"))
        assertTrue(rules("대외비").contains("대외비"))
    }

    // 오탐 방지
    @Test
    fun ordinaryTextPasses() {
        assertFalse(blocked("오늘 회의 자료 정리해줘"))
        assertFalse(blocked("안녕 좋은 날씨야"))
        assertFalse(blocked("내일 오전 10시에 미팅"))
        assertFalse(blocked("대나무 숲을 걸었다"))
    }
}
