package com.kingzcheung.xime.ai

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.kingzcheung.xime.ui.keyboard.AiChatPanel

/**
 * 无输入框场景下随时呼出的半透明 AI 问答浮窗 Activity。
 *
 * 与输入法内的 AiChatPanel 共享同一份 [AiChatRepository] 会话状态；
 * 点半透明遮罩或面板右上角「返回键盘」即可关闭。
 */
class AiChatPopupActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val dark = isSystemInDarkTheme()
            val bgColor = if (dark) Color(0xFF1E1F22) else Color(0xFFF3F4F6)
            val keyBgColor = if (dark) Color(0xFF2B2D31) else Color(0xFFFFFFFF)
            val textColor = if (dark) Color(0xFFF2F3F5) else Color(0xFF18181B)
            val accentColor = Color(0xFF2563EB)

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.42f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { finish() },
                    )
                    .navigationBarsPadding()
                    .imePadding(),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 12.dp)
                        .height(360.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                ) {
                    AiChatPanel(
                        backgroundColor = bgColor,
                        keyBgColor = keyBgColor,
                        keyTextColor = textColor,
                        accentColor = accentColor,
                        bottomPaddingDp = 0f,
                        onBack = { finish() },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}
