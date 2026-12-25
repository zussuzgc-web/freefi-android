package com.freeturn.app.ui.screens.clientsetup

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.freeturn.app.R
import com.freeturn.app.data.config.RtcMethod
import com.freeturn.app.ui.components.LabeledTextField
import com.freeturn.app.ui.components.SectionLabel
import com.freeturn.app.ui.components.SettingsCard
import com.freeturn.app.ui.components.SettingsFieldSlot
import com.freeturn.app.ui.components.SettingsRowDivider
import com.freeturn.app.ui.theme.Spacing
import com.freeturn.app.ui.util.redact

@Composable
internal fun RtcMethodCard(
    method: String,
    onMethod: (String) -> Unit,
    room: String,
    onRoom: (String) -> Unit,
    key: String,
    onKey: (String) -> Unit,
    token: String,
    onToken: (String) -> Unit,
    privacyMode: Boolean
) {
    SectionLabel(stringResource(R.string.rtc_method_title))
    SettingsCard {
        SettingsFieldSlot {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    FilterChip(
                        selected = method == RtcMethod.VK,
                        onClick = { if (!privacyMode) onMethod(RtcMethod.VK) },
                        label = { Text(stringResource(R.string.rtc_method_vk)) },
                        enabled = !privacyMode
                    )
                    FilterChip(
                        selected = method == RtcMethod.FAST,
                        onClick = { if (!privacyMode) onMethod(RtcMethod.FAST) },
                        label = { Text(stringResource(R.string.rtc_method_fast)) },
                        enabled = !privacyMode
                    )
                    FilterChip(
                        selected = method == RtcMethod.TELEMOST,
                        onClick = { if (!privacyMode) onMethod(RtcMethod.TELEMOST) },
                        label = { Text(stringResource(R.string.rtc_method_telemost)) },
                        enabled = !privacyMode
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    FilterChip(
                        selected = method == RtcMethod.VK_TEAMS_TURN,
                        onClick = { if (!privacyMode) onMethod(RtcMethod.VK_TEAMS_TURN) },
                        label = { Text(stringResource(R.string.rtc_method_vkteams_turn)) },
                        enabled = !privacyMode
                    )
                    FilterChip(
                        selected = method == RtcMethod.YANDEX_TURN,
                        onClick = { if (!privacyMode) onMethod(RtcMethod.YANDEX_TURN) },
                        label = { Text(stringResource(R.string.rtc_method_yandex_turn)) },
                        enabled = !privacyMode
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    FilterChip(
                        selected = method == RtcMethod.VKTEAMS,
                        onClick = { if (!privacyMode) onMethod(RtcMethod.VKTEAMS) },
                        label = { Text(stringResource(R.string.rtc_method_vkteams)) },
                        enabled = !privacyMode
                    )
                }
            }
        }
        if (method == RtcMethod.FAST) {
            SettingsRowDivider()
            SettingsFieldSlot {
                Text(stringResource(R.string.rtc_fast_hint))
            }
        } else if (method == RtcMethod.VK_TEAMS_TURN) {
            SettingsRowDivider()
            SettingsFieldSlot {
                Text(stringResource(R.string.rtc_vkteams_turn_hint))
            }
        } else if (method == RtcMethod.YANDEX_TURN) {
            SettingsRowDivider()
            SettingsFieldSlot {
                LabeledTextField(
                    value = room.redact(privacyMode),
                    onValueChange = { if (!privacyMode) onRoom(it) },
                    labelRes = R.string.rtc_yandex_room_label,
                    placeholderRes = R.string.rtc_yandex_room_label,
                    supportingRes = R.string.rtc_yandex_turn_hint,
                    isError = false,
                    errorRes = R.string.rtc_missing,
                    readOnly = privacyMode,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text)
                )
            }
        } else if (method == RtcMethod.TELEMOST) {
            SettingsRowDivider()
            SettingsFieldSlot {
                LabeledTextField(
                    value = room.redact(privacyMode),
                    onValueChange = { if (!privacyMode) onRoom(it) },
                    labelRes = R.string.rtc_room_label,
                    placeholderRes = R.string.rtc_room_label,
                    supportingRes = R.string.rtc_telemost_hint,
                    isError = room.isBlank(),
                    errorRes = R.string.rtc_missing,
                    readOnly = privacyMode,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
                )
            }
            if (key.isBlank()) {
                SettingsRowDivider()
                SettingsFieldSlot {
                    LabeledTextField(
                        value = key.redact(privacyMode),
                        onValueChange = { if (!privacyMode) onKey(it) },
                        labelRes = R.string.rtc_key_label,
                        placeholderRes = R.string.rtc_key_label,
                        supportingRes = R.string.rtc_key_support,
                        isError = key.length != 64,
                        errorRes = R.string.rtc_missing,
                        readOnly = privacyMode,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text)
                    )
                }
            }
        } else if (RtcMethod.isRtc(method)) {
            if (method == RtcMethod.VKTEAMS) {
                SettingsRowDivider()
                SettingsFieldSlot {
                    Text(stringResource(R.string.rtc_vkteams_hint))
                }
            }
            SettingsRowDivider()
            SettingsFieldSlot {
                LabeledTextField(
                    value = room.redact(privacyMode),
                    onValueChange = { if (!privacyMode) onRoom(it) },
                    labelRes = R.string.rtc_room_label,
                    placeholderRes = R.string.rtc_room_label,
                    supportingRes = R.string.rtc_room_support,
                    isError = room.isBlank(),
                    errorRes = R.string.rtc_missing,
                    readOnly = privacyMode,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
                )
            }
            SettingsRowDivider()
            SettingsFieldSlot {
                LabeledTextField(
                    value = key.redact(privacyMode),
                    onValueChange = { if (!privacyMode) onKey(it) },
                    labelRes = R.string.rtc_key_label,
                    placeholderRes = R.string.rtc_key_label,
                    supportingRes = R.string.rtc_key_support,
                    isError = key.length != 64,
                    errorRes = R.string.rtc_missing,
                    readOnly = privacyMode,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text)
                )
            }
            if (method != RtcMethod.VKTEAMS) {
                SettingsRowDivider()
                SettingsFieldSlot {
                    LabeledTextField(
                        value = token.redact(privacyMode),
                        onValueChange = { if (!privacyMode) onToken(it) },
                        labelRes = R.string.rtc_token_label,
                        placeholderRes = R.string.rtc_token_label,
                        readOnly = privacyMode,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text)
                    )
                }
            }
        }
    }
}
