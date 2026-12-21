package com.kingzcheung.xime.ai

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * 虚空输入框 + AI 问答半透明浮窗（无输入框时通过通知栏常驻入口或控制中心磁贴一键呼出）。
 *
 * 特点：
 * - 打开自动聚焦底部「虚空输入框」并拉起完整系统输入法（CyIME），方便随时打字/语音/手写并一键复制；
 * - 顶部支持「新对话」（清空历史防止上下文爆掉）、「+通知栏」（挂载常驻入口）、「+磁贴」（申请添加到控制中心）；
 * - 与输入法内 AiChatPanel 共享同一份 [AiChatRepository] 会话。
 */
class AiChatPopupActivity : ComponentActivity() {

    private val requestNotifPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && AiChatShortcutHelper.showPersistentNotification(this)) {
            Toast.makeText(this, "已挂载到左上角通知栏", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "未获得通知权限，请在系统设置开启通知", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AiChatRepository.init(this)
        // 若已有通知权限，自动刷新常驻通知入口
        AiChatShortcutHelper.showPersistentNotification(this)

        setContent {
            PopupScreen(
                onClose = { finish() },
                onPinNotification = { triggerPersistentNotification() },
                onAddTile = {
                    AiChatShortcutHelper.requestAddQuickSettingsTile(this) { msg ->
                        runOnUiThread {
                            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onCopy = { text -> copyToClipboard(text) },
                onReadClipboard = { readClipboard() },
            )
        }
    }

    private fun triggerPersistentNotification() {
        if (AiChatShortcutHelper.hasNotificationPermission(this)) {
            if (AiChatShortcutHelper.showPersistentNotification(this)) {
                Toast.makeText(this, "已挂载到左上角通知栏", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "通知挂载失败", Toast.LENGTH_SHORT).show()
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestNotifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun copyToClipboard(text: String) {
        if (text.isBlank()) return
        try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            cm.setPrimaryClip(ClipData.newPlainText("CyIME AI", text))
            Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
        }
    }

    private fun readClipboard(): String? {
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
            val clip = cm.primaryClip ?: return null
            if (clip.itemCount <= 0) return null
            clip.getItemAt(0).coerceToText(this)?.toString()
        } catch (_: Exception) {
            null
        }
    }
}

@Composable
private fun PopupScreen(
    onClose: () -> Unit,
    onPinNotification: () -> Unit,
    onAddTile: () -> Unit,
    onCopy: (String) -> Unit,
    onReadClipboard: () -> String?,
) {
    val dark = isSystemInDarkTheme()
    val bgColor = if (dark) Color(0xFF1E1F22) else Color(0xFFF3F4F6)
    val cardColor = if (dark) Color(0xFF2B2D31) else Color(0xFFFFFFFF)
    val textColor = if (dark) Color(0xFFF2F3F5) else Color(0xFF18181B)
    val accentColor = Color(0xFF2563EB)

    val messages by AiChatRepository.messages.collectAsState()
    val isThinking by AiChatRepository.isThinking.collectAsState()
    val draft by AiChatRepository.draft.collectAsState()
    val sessionNumber by AiChatRepository.sessionNumber.collectAsState()
    val activeEndpoint by AiChatRepository.activeEndpointLabel.collectAsState()
    var showEndpointBar by remember { mutableStateOf(false) }
    var endpointInput by remember { mutableStateOf(AiChatRepository.getEffectiveBaseUrlsText()) }
    val listState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(Unit) {
        delay(120)
        try {
            focusRequester.requestFocus()
            keyboardController?.show()
        } catch (_: Exception) {
        }
    }

    val lastContentLen = messages.lastOrNull()?.content?.length ?: 0
    LaunchedEffect(messages.size, lastContentLen) {
        if (messages.isNotEmpty()) {
            listState.scrollToItem(messages.lastIndex)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.42f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClose,
            )
            .navigationBarsPadding()
            .imePadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(bgColor)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 顶部栏：标题 + 新对话 + 通知栏 + 磁贴 + 关闭
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (sessionNumber > 1) "AI #$sessionNumber" else "AI 问答",
                        color = textColor,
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
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    PopupChip("线路", if (showEndpointBar) accentColor else cardColor, if (showEndpointBar) Color.White else textColor) {
                        if (!showEndpointBar) endpointInput = AiChatRepository.getEffectiveBaseUrlsText()
                        showEndpointBar = !showEndpointBar
                    }
                    PopupChip("新对话", cardColor, textColor) {
                        AiChatRepository.newConversation()
                    }
                    PopupChip("+通知栏", cardColor, textColor, onClick = onPinNotification)
                    PopupChip("+磁贴", cardColor, textColor, onClick = onAddTile)
                    PopupChip("关闭", cardColor, textColor, onClick = onClose)
                }
            }

            if (showEndpointBar) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(cardColor)
                        .padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "当前线路：$activeEndpoint（支持逗号分隔多地址自动回退）",
                        color = textColor.copy(alpha = 0.7f),
                        fontSize = 10.sp,
                        maxLines = 1,
                    )
                    BasicTextField(
                        value = endpointInput,
                        onValueChange = { endpointInput = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp))
                            .background(bgColor)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        textStyle = TextStyle(color = textColor, fontSize = 11.sp),
                        cursorBrush = SolidColor(accentColor),
                        maxLines = 2,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PopupChip("保存线路", accentColor, Color.White) {
                            AiChatRepository.setCustomBaseUrls(endpointInput)
                            showEndpointBar = false
                        }
                        PopupChip("恢复默认", bgColor, textColor) {
                            AiChatRepository.setCustomBaseUrls("")
                            endpointInput = AiChatRepository.getEffectiveBaseUrlsText()
                            showEndpointBar = false
                        }
                    }
                }
            }

            // 中部对话区（高度自适应，避免把完整输入法挤出屏幕）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 230.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(cardColor.copy(alpha = 0.55f)),
            ) {
                if (messages.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "下方虚空输入框已就绪：可自由打字复制，或直接点发送问 AI",
                            color = textColor.copy(alpha = 0.55f),
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 12.dp),
                        )
                    }
                } else {
                    SelectionContainer {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(messages, key = { it.id }) { msg ->
                                PopupMessageItem(
                                    message = msg,
                                    textColor = textColor,
                                    accentColor = accentColor,
                                    bubbleBg = cardColor,
                                    onCopy = onCopy,
                                )
                            }
                        }
                    }
                }
            }

            // 底部「虚空输入框」：直接调用完整输入法输入，支持一键复制/粘贴/发送/清空
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 42.dp, max = 96.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(cardColor)
                    .border(
                        width = 0.8.dp,
                        color = accentColor.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(10.dp),
                    )
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (draft.isEmpty()) {
                    Text(
                        text = "虚空输入框：用输入法打字/语音/手写，或粘贴问题...",
                        color = textColor.copy(alpha = 0.42f),
                        fontSize = 13.sp,
                    )
                }
                BasicTextField(
                    value = draft,
                    onValueChange = { AiChatRepository.updateDraft(it) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                    textStyle = TextStyle(
                        color = textColor,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    ),
                    cursorBrush = SolidColor(accentColor),
                    maxLines = 4,
                )
            }

            // 底部按钮行：复制草稿 / 粘贴 / 清空 / 发送
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PopupChip(
                    text = "复制输入",
                    bg = cardColor,
                    fg = if (draft.isNotBlank()) textColor else textColor.copy(alpha = 0.4f),
                    enabled = draft.isNotBlank(),
                    onClick = { onCopy(draft) },
                )
                PopupChip(
                    text = "粘贴",
                    bg = cardColor,
                    fg = textColor,
                    onClick = {
                        val clip = onReadClipboard()
                        if (!clip.isNullOrBlank()) {
                            AiChatRepository.updateDraft(if (draft.isBlank()) clip else "$draft\n$clip")
                        }
                    },
                )
                PopupChip(
                    text = "清空",
                    bg = cardColor,
                    fg = textColor,
                    onClick = { AiChatRepository.clearDraft() },
                )
                Spacer(Modifier.weight(1f))
                PopupChip(
                    text = if (isThinking) "生成中..." else "发送给 AI",
                    bg = if (draft.isNotBlank() && !isThinking) accentColor else cardColor,
                    fg = if (draft.isNotBlank() && !isThinking) Color.White else textColor.copy(alpha = 0.45f),
                    enabled = draft.isNotBlank() && !isThinking,
                    onClick = { AiChatRepository.sendMessage() },
                )
            }
        }
    }
}

@Composable
private fun PopupMessageItem(
    message: AiChatMessage,
    textColor: Color,
    accentColor: Color,
    bubbleBg: Color,
    onCopy: (String) -> Unit,
) {
    val isUser = message.role == "user"
    val roleLabel = if (isUser) "我" else "AI"
    val labelColor = when {
        message.isError -> Color(0xFFD32F2F)
        isUser -> accentColor
        else -> textColor.copy(alpha = 0.72f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (isUser) accentColor.copy(alpha = 0.12f) else bubbleBg)
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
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
                    color = textColor.copy(alpha = 0.55f),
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
            color = if (message.isError) Color(0xFFD32F2F) else textColor,
            fontSize = 12.sp,
            lineHeight = 17.sp,
        )
    }
}

@Composable
private fun PopupChip(
    text: String,
    bg: Color,
    fg: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}
