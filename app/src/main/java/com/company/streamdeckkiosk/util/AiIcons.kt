package com.company.streamdeckkiosk.util

import com.company.streamdeckkiosk.R
import com.company.streamdeckkiosk.data.AiSettings

/**
 * AI 슬롯(타일)에 표시할 브랜드 스타일 아이콘.
 *
 * 프로필의 프로바이더에 따라 OpenAI(육각 매듭) · Gemini(4각 스파클) · Claude(12방향 선버스트)
 * 벡터 드로어블을 고른다. 알 수 없는 프로바이더는 기존 채팅 아이콘을 쓴다.
 */
object AiIcons {

    fun drawableFor(provider: String?): Int = when (provider) {
        AiSettings.PROVIDER_GEMINI -> R.drawable.ic_ai_gemini
        AiSettings.PROVIDER_CLAUDE -> R.drawable.ic_ai_claude
        AiSettings.PROVIDER_OPENAI -> R.drawable.ic_ai_openai
        else -> R.drawable.ic_ai_chat
    }
}
