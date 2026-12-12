package com.freeturn.app.ui.screens.support

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import android.widget.Toast
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.freeturn.app.R
import com.freeturn.app.domain.share.SupportAttachment
import com.freeturn.app.domain.share.SupportMessage
import com.freeturn.app.ui.theme.ColorMath
import com.freeturn.app.ui.theme.Spacing
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** «12:45 05.11» - метка времени сообщения/чата. */
private val MESSAGE_TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm dd.MM")

private const val BUBBLE_LUMINANCE_CUTOFF = 0.179f
private fun readableOn(bg: Color): Color =
    if (ColorMath.relativeLuminance(bg.toArgb()) > BUBBLE_LUMINANCE_CUTOFF) Color.Black else Color.White

/** Общие визуальные примитивы чатов поддержки (пользователь и админ). */

internal fun formatMessageTime(epochSeconds: Long): String = try {
    MESSAGE_TIME_FORMAT.format(Instant.ofEpochSecond(epochSeconds).atZone(ZoneId.systemDefault()))
} catch (e: Exception) {
    ""
}

private fun formatAttachmentSize(size: Long): String = when {
    size >= 1024L * 1024 -> "%.1f МБ".format(size / (1024.0 * 1024.0))
    size >= 1024L -> "%.1f КБ".format(size / 1024.0)
    else -> "$size Б"
}

/** Пузырь сообщения: [own] - свой (справа), иначе ответ собеседника (слева).
 *  Долгое нажатие копирует текст сообщения в буфер обмена. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MessageBubble(
    message: SupportMessage,
    own: Boolean,
    onAttachmentClick: ((SupportAttachment) -> Unit)? = null
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val copyText = message.text.isNotBlank()
    val bubbleColor = if (own) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val bubbleContent = readableOn(bubbleColor)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (own) Arrangement.End else Arrangement.Start
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .combinedClickable(
                    enabled = copyText,
                    onLongClick = if (copyText) {
                        {
                            clipboard.setText(AnnotatedString(message.text))
                            Toast.makeText(context, R.string.support_copied, Toast.LENGTH_SHORT).show()
                        }
                    } else null,
                    onClick = {}
                )
                .background(
                    color = bubbleColor,
                    shape = RoundedCornerShape(16.dp)
                )
                .padding(horizontal = Spacing.md, vertical = Spacing.sm)
        ) {
            val attachment = message.attachment
            if (attachment != null) {
                Row(
                    modifier = Modifier
                        .padding(bottom = Spacing.xs)
                        .border(
                            1.dp,
                            bubbleContent.copy(alpha = 0.25f),
                            RoundedCornerShape(12.dp)
                        )
                        .then(
                            if (onAttachmentClick != null) {
                                Modifier.clickable { onAttachmentClick(attachment) }
                            } else Modifier
                        )
                        .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painterResource(R.drawable.attach_file_24px),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = bubbleContent
                    )
                    Spacer(Modifier.width(Spacing.xs))
                    Column {
                        Text(
                            attachment.name.ifBlank { stringResource(R.string.support_attachment) },
                            style = MaterialTheme.typography.labelMedium,
                            color = bubbleContent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            formatAttachmentSize(attachment.size),
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = bubbleContent
                        )
                    }
                }
            }
            if (message.text.isNotBlank()) {
                Text(
                    message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = bubbleContent
                )
            }
            Text(
                formatMessageTime(message.t),
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = bubbleContent
            )
        }
    }
}

/** Поле ввода + кнопка отправки; кнопка гаснет, пока сообщение уходит. */
@Composable
internal fun ChatInputRow(
    input: String,
    onInput: (String) -> Unit,
    sending: Boolean,
    onAttach: (() -> Unit)? = null,
    onSend: () -> Unit,
    pendingName: String? = null,
    onCancelPending: () -> Unit = {},
    sendingAttachmentName: String? = null
) {
    Surface(tonalElevation = 3.dp) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = Spacing.md, vertical = Spacing.sm)
        ) {
            if (sendingAttachmentName != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(Spacing.xs))
                    Text(
                        stringResource(R.string.support_sending_attachment, sendingAttachmentName),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            if (pendingName != null) {
                Row(
                    modifier = Modifier.padding(bottom = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painterResource(R.drawable.attach_file_24px),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        pendingName,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = Spacing.xs)
                    )
                    IconButton(onClick = onCancelPending, enabled = !sending) {
                        Icon(
                            painterResource(R.drawable.delete_24px),
                            contentDescription = stringResource(R.string.support_attach_remove)
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
            ) {
                if (onAttach != null) {
                    IconButton(onClick = onAttach, enabled = !sending) {
                        Icon(
                            painterResource(R.drawable.attach_file_24px),
                            contentDescription = stringResource(R.string.support_attach)
                        )
                    }
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = onInput,
                    modifier = Modifier.weight(1f),
                    label = {
                        Text(
                            if (pendingName != null) {
                                stringResource(R.string.support_caption_hint)
                            } else {
                                stringResource(R.string.support_input_hint)
                            }
                        )
                    },
                    maxLines = 4
                )
                IconButton(
                    onClick = onSend,
                    enabled = !sending && (input.isNotBlank() || pendingName != null)
                ) {
                    Icon(
                        painterResource(R.drawable.send_24px),
                        contentDescription = stringResource(R.string.support_send)
                    )
                }
            }
        }
    }
}
