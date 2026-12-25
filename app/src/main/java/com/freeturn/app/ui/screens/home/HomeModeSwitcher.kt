package com.freeturn.app.ui.screens.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.freeturn.app.R
import com.freeturn.app.data.config.BypassMode
import com.freeturn.app.ui.components.newYearSnowCap
import com.freeturn.app.ui.theme.Spacing
import kotlinx.coroutines.delay

@Composable
internal fun HomeModeSwitcher(
    method: String,
    enabled: Boolean,
    festive: Boolean,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val selected = method.takeIf { it in BypassMode.VALUES }.orEmpty()
    var warningVisible by remember { mutableStateOf(false) }
    var warningMode by remember { mutableStateOf<String?>(null) }
    var warningNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(warningNonce) {
        if (warningNonce > 0) {
            warningVisible = true
            delay(4_000)
            warningVisible = false
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Spacing.xs)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm, Alignment.CenterHorizontally)
        ) {
            FilterChip(
                selected = selected == BypassMode.VK,
                onClick = {
                    warningMode = BypassMode.VK
                    warningNonce++
                    onSelect(BypassMode.VK)
                },
                enabled = enabled,
                modifier = Modifier.newYearSnowCap(festive, MaterialTheme.shapes.small, charmIndex = 2),
                label = { Text(stringResource(R.string.home_mode_vk)) }
            )
            FilterChip(
                selected = selected == BypassMode.VK_TEAMS,
                onClick = {
                    warningVisible = false
                    warningMode = null
                    onSelect(BypassMode.VK_TEAMS)
                },
                enabled = enabled,
                modifier = Modifier.newYearSnowCap(festive, MaterialTheme.shapes.small, charmIndex = 0),
                label = { Text(stringResource(R.string.home_mode_vk_teams)) }
            )
            FilterChip(
                selected = selected == BypassMode.VKTEAMS,
                onClick = {
                    warningMode = BypassMode.VKTEAMS
                    warningNonce++
                    onSelect(BypassMode.VKTEAMS)
                },
                enabled = enabled,
                modifier = Modifier.newYearSnowCap(festive, MaterialTheme.shapes.small, charmIndex = 1),
                label = { Text(stringResource(R.string.home_mode_vkteams)) }
            )
        }
        val activeWarning = warningMode?.takeIf { it == selected }
        var lastWarningMode by remember { mutableStateOf(BypassMode.VK) }
        if (activeWarning != null) lastWarningMode = activeWarning
        AnimatedVisibility(
            visible = warningVisible && activeWarning != null,
            enter = fadeIn() + expandVertically() + slideInVertically { -it / 2 },
            exit = fadeOut() + shrinkVertically() + slideOutVertically { -it / 2 }
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer
            ) {
                Text(
                    text = stringResource(
                        if (lastWarningMode == BypassMode.VKTEAMS) {
                            R.string.home_mode_vkteams_warning
                        } else {
                            R.string.home_mode_vk_warning
                        }
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs)
                )
            }
        }
    }
}
