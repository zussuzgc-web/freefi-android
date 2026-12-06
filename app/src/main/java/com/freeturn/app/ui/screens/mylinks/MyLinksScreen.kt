@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class
)

package com.freeturn.app.ui.screens.mylinks

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.freeturn.app.R
import com.freeturn.app.domain.share.LinkImportBus
import com.freeturn.app.domain.share.MyLink
import com.freeturn.app.ui.components.InlineErrorCard
import com.freeturn.app.ui.components.SettingsBackButton
import com.freeturn.app.ui.components.SettingsContentMaxWidth
import com.freeturn.app.ui.components.SettingsEntryRow
import com.freeturn.app.ui.components.SettingsGroup
import com.freeturn.app.ui.components.SettingsGroupItem
import com.freeturn.app.ui.screens.vkauth.VkLoginActivity
import com.freeturn.app.ui.theme.Spacing
import com.freeturn.app.viewmodel.mylinks.MyLinksError
import com.freeturn.app.viewmodel.mylinks.MyLinksState
import org.koin.compose.koinInject
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * «Мои ссылки»: ссылки, закреплённые за ВК-аккаунтом (тихий bind при
 * подключении). Тап по строке отправляет ссылку на импорт и закрывает экран -
 * ImportSheet поднимется сам.
 */
@Composable
fun MyLinksScreen(
    state: MyLinksState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onImported: () -> Unit
) {
    val linkBus = koinInject<LinkImportBus>()
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    // Возврат с экрана входа в ВК: список сам тянет свежий vk_id.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) onRefresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.mylinks_title)) },
                navigationIcon = { SettingsBackButton(onBack) },
                actions = {
                    IconButton(onClick = onRefresh) {
                        Icon(
                            painterResource(R.drawable.refresh_24px),
                            contentDescription = stringResource(R.string.mylinks_refresh),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                scrollBehavior = scrollBehavior
            )
        },
        // Экран всегда внутри NavigationSuite - нижний бар сам держит навбар-инсет.
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = SettingsContentMaxWidth)
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.lg)
            ) {
                state.error?.let { error ->
                    InlineErrorCard(
                        stringResource(
                            if (error == MyLinksError.RateLimited) {
                                R.string.mylinks_rate_limited
                            } else {
                                R.string.mylinks_error
                            }
                        )
                    )
                }
                if (!state.loading && state.links.isEmpty() && state.error == null) {
                    MyLinksEmptyCard(onLogin = { context.startActivity(Intent(context, VkLoginActivity::class.java)) })
                }
                if (state.links.isNotEmpty()) {
                    SettingsGroup {
                        state.links.forEachIndexed { index, link ->
                            SettingsGroupItem(index, state.links.size) {
                                SettingsEntryRow(
                                    iconRes = R.drawable.link_24px,
                                    title = link.name.ifBlank { link.cid },
                                    subtitle = linkSubtitle(link),
                                    onClick = {
                                        linkBus.offer(link.link)
                                        onImported()
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MyLinksEmptyCard(onLogin: () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(Spacing.md)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    painterResource(R.drawable.info_24px),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onTertiaryContainer
                )
                Spacer(Modifier.width(Spacing.md))
                Column {
                    Text(
                        stringResource(R.string.mylinks_empty_title),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                    Text(
                        stringResource(R.string.mylinks_empty_text),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
            TextButton(
                onClick = onLogin,
                modifier = Modifier.align(Alignment.End)
            ) {
                Text(stringResource(R.string.mylinks_login))
            }
        }
    }
}

@Composable
private fun linkSubtitle(link: MyLink): String {
    val date = remember(link.boundAt) {
        if (link.boundAt > 0L) {
            DateFormat.getDateInstance(DateFormat.DEFAULT, Locale.getDefault())
                .format(Date(link.boundAt * 1000L))
        } else {
            ""
        }
    }
    return date.ifBlank { link.cid.take(8) }
}
