package com.kingzcheung.xime.ui.keyboard

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kingzcheung.xime.ai.AiChatMessage
import com.kingzcheung.xime.ai.AiChatRepository
import com.kingzcheung.xime.ai.AiChatShortcutHelper

/**
 * 极简内置 AI 问答面板（MVP）。
 *
 * 严格使用外层容器传入的 [modifier]（`fillMaxWidth().fillMaxHeight()`），
 * 高度完全锁定与主键盘一致，不拉高、不导致宿主界面跳动。
 * 不使用 TextField 获取焦点，直接通过显式「粘贴」按钮读取系统剪贴板。
 */
@Composable
fun AiChatPanel(
    backgroundColor: Color,
    keyBgColor: Color,
    keyTextColor: Color,
    accentColor: Color,
    bottomPaddingDp: Float = 0f,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { AiChatRepository.init(context) }
    val messages by AiChatRepository.messages.collectAsState()
    val isThinking by AiChatRepository.isThinking.collectAsState()
    val draft by AiChatRepository.draft.collectAsState()
    val sessionNumber by AiChatRepository.sessionNumber.collectAsState()
    val listState = rememberLazyListState()

    val lastContentLen = messages.lastOrNull()?.content?.length ?: 0
    LaunchedEffect(messages.size, lastContentLen) {
        if (messages.isNotEmpty()) {
            listState.scrollToItem(messages.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(backgroundColor)
            .padding(
                start = 8.dp,
                end = 8.dp,
                top = 6.dp,
                bottom = (6f + bottomPaddingDp).dp,
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 顶部状态栏：标题 + 新对话 + 浮窗 + 返回主键盘
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (sessionNumber > 1) "AI 问答 #$sessionNumber" else "AI 问答",
                    color = keyTextColor,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (isThinking) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "思考中...",
                        color = accentColor,
                        fontSize = 11.sp,
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PanelActionChip(
                    text = "新对话",
                    backgroundColor = keyBgColor,
                    textColor = keyTextColor,
                    onClick = { AiChatRepository.newConversation() },
                )
                PanelActionChip(
                    text = "浮窗",
                    backgroundColor = keyBgColor,
                    textColor = keyTextColor,
                    onClick = { AiChatShortcutHelper.openPopup(context) },
                )
                PanelActionChip(
                    text = "返回键盘",
                    backgroundColor = keyBgColor,
                    textColor = keyTextColor,
                    onClick = onBack,
                )
            }
        }

        // 中部消息区：纯文本多轮对话列表
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(keyBgColor.copy(alpha = 0.45f)),
        ) {
            if (messages.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "复制问题后点下方「粘贴」，再点「发送」",
                        color = keyTextColor.copy(alpha = 0.55f),
                        fontSize = 12.sp,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(messages, key = { it.id }) { msg ->
                        ChatMessageRow(
                            message = msg,
                            keyTextColor = keyTextColor,
                            accentColor = accentColor,
                            bubbleBgColor = keyBgColor,
                            onCopy = { copyTextToClipboard(context, it) },
                        )
                    }
                }
            }
        }

        // 底部发送区：只读草稿显示框 + 粘贴 / 发送 / 清空
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 36.dp, max = 56.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(keyBgColor.copy(alpha = 0.75f))
                    .border(
                        width = 0.5.dp,
                        color = keyTextColor.copy(alpha = 0.18f),
                        shape = RoundedCornerShape(8.dp),
                    )
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = draft.ifBlank { "待发送草稿（点粘贴填入）" },
                    color = if (draft.isBlank()) keyTextColor.copy(alpha = 0.45f) else keyTextColor,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            PanelActionChip(
                text = "粘贴",
                backgroundColor = keyBgColor,
                textColor = keyTextColor,
                onClick = {
                    val clipText = readClipboardText(context)
                    if (!clipText.isNullOrBlank()) {
                        AiChatRepository.updateDraft(clipText)
                    }
                },
            )
            PanelActionChip(
                text = "发送",
                backgroundColor = if (draft.isNotBlank() && !isThinking) accentColor else keyBgColor.copy(alpha = 0.6f),
                textColor = if (draft.isNotBlank() && !isThinking) Color.White else keyTextColor.copy(alpha = 0.45f),
                enabled = draft.isNotBlank() && !isThinking,
                onClick = { AiChatRepository.sendMessage() },
            )
            PanelActionChip(
                text = "清空",
                backgroundColor = keyBgColor,
                textColor = keyTextColor,
                onClick = {
                    if (draft.isNotEmpty()) {
                        AiChatRepository.clearDraft()
                    } else {
                        AiChatRepository.clearConversation()
                    }
                },
            )
        }
    }
}

@Composable
private fun ChatMessageRow(
    message: AiChatMessage,
    keyTextColor: Color,
    accentColor: Color,
    bubbleBgColor: Color,
    onCopy: (String) -> Unit,
) {
    val isUser = message.role == "user"
    val roleLabel = if (isUser) "我" else "AI"
    val labelColor = when {
        message.isError -> Color(0xFFD32F2F)
        isUser -> accentColor
        else -> keyTextColor.copy(alpha = 0.75f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(
                if (isUser) accentColor.copy(alpha = 0.12f)
                else bubbleBgColor.copy(alpha = 0.85f)
            )
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = roleLabel,
                color = labelColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            )
            if (message.content.isNotBlank()) {
                Text(
                    text = "复制",
                    color = keyTextColor.copy(alpha = 0.55f),
                    fontSize = 10.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { onCopy(message.content) }
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }
        Text(
            text = message.content.ifEmpty { "..." },
            color = if (message.isError) Color(0xFFD32F2F) else keyTextColor,
            fontSize = 12.sp,
            lineHeight = 16.sp,
        )
    }
}

@Composable
private fun PanelActionChip(
    text: String,
    backgroundColor: Color,
    textColor: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(backgroundColor)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

private fun readClipboardText(context: Context): String? {
    return try {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount <= 0) return null
        clip.getItemAt(0).coerceToText(context)?.toString()
    } catch (_: Exception) {
        null
    }
}

private fun copyTextToClipboard(context: Context, text: String) {
    try {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("CyIME AI", text))
        Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
    } catch (_: Exception) {
    }
}
