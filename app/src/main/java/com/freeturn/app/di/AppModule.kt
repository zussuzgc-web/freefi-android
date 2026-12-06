package com.freeturn.app.di

import com.freeturn.app.data.AppPreferences
import com.freeturn.app.domain.backup.BackupManager
import com.freeturn.app.domain.update.AppUpdater
import com.freeturn.app.domain.notice.NoticeRepository
import com.freeturn.app.domain.vkauth.VkCallCreator
import com.freeturn.app.domain.share.LinkImportBus
import com.freeturn.app.domain.share.LinkBinder
import com.freeturn.app.domain.share.MyLinkPrefs
import com.freeturn.app.domain.share.MyLinksApi
import com.freeturn.app.domain.share.MyLinksClient
import com.freeturn.app.domain.share.StatusdClient
import com.freeturn.app.domain.share.SubscriptionSyncer
import com.freeturn.app.domain.proxy.OlcEngine
import com.freeturn.app.domain.proxy.ProxyEngine
import com.freeturn.app.domain.proxy.ProxyOrchestrator
import com.freeturn.app.domain.proxy.ProxyServiceLauncher
import com.freeturn.app.service.AndroidProxyServiceLauncher
import com.freeturn.app.domain.ssh.SSHManager
import com.freeturn.app.domain.server.ServerSetupRepository
import com.freeturn.app.domain.share.ShareRepository
import com.freeturn.app.domain.ssh.SshRepository
import com.freeturn.app.viewmodel.admin.AdminViewModel
import com.freeturn.app.viewmodel.pay.PayViewModel
import com.freeturn.app.viewmodel.share.ImportViewModel
import com.freeturn.app.viewmodel.mylinks.MyLinksViewModel
import com.freeturn.app.viewmodel.proxy.ProxyViewModel
import com.freeturn.app.viewmodel.server.ServerSetupViewModel
import com.freeturn.app.viewmodel.server.ServerViewModel
import com.freeturn.app.viewmodel.settings.SettingsViewModel
import com.freeturn.app.viewmodel.share.ShareViewModel
import com.freeturn.app.viewmodel.stats.StatsViewModel
import com.freeturn.app.domain.support.AdminUnreadTracker
import com.freeturn.app.domain.support.ChatTransport
import com.freeturn.app.domain.support.SupportAttachmentStore
import com.freeturn.app.domain.support.SupportUnreadTracker
import com.freeturn.app.viewmodel.support.AdminChatViewModel
import com.freeturn.app.viewmodel.support.SupportChatViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.module

val appModule = module {
    single { AppPreferences(androidContext()) }
    single<ProxyServiceLauncher> { AndroidProxyServiceLauncher(androidContext(), get()) }
    // Ядро одно на процесс: сессия переживает пересоздание сервиса.
    // noBackupFilesDir: состояние ядра приватное и не должно уезжать в облачный бэкап.
    single { ProxyEngine(androidContext().noBackupFilesDir.absolutePath) }
    single { OlcEngine() }
    // factory: каждому потребителю свой SSHManager - lastSeenFingerprint (TOFU) не должен
    // делиться между живой сессией и мастером/шарингом.
    factory { SSHManager() }
    single { SshRepository(androidContext(), get()) }
    single { AppUpdater(androidContext()) }
    // Глобальное объявление сервера: текст правится админом из приложения (control.sh).
    single { NoticeRepository(androidContext(), get()) }
    single { BackupManager(get()) }
    single { ProxyOrchestrator(get(), get(), get()) }
    // factory: своя SSH-сессия на каждый прогон мастера, живой SshRepository не трогаем.
    factory { ServerSetupRepository(androidContext(), get()) }
    // factory по той же причине: SSH-операции шаринга не делят сессию с активным сервером.
    factory { ShareRepository(androidContext(), get()) }
    single { LinkImportBus() }
    // Статус подписки гостя: HTTP к statusd на сервере без SSH.
    single { StatusdClient(androidContext()) }
    single { SubscriptionSyncer(androidContext(), get(), get()) }
    // «Мои ссылки»: закрепление за ВК (LinkBinder) и восстановление (MyLinksViewModel).
    single<MyLinksApi> { MyLinksClient() }
    single<MyLinkPrefs> { get<AppPreferences>() }
    single { LinkBinder(get(), get()) }
    // Транспорт чата поддержки: перебор основного/запасных адресов чата.
    single { ChatTransport(get(), get()) }
    single { SupportAttachmentStore(androidContext()) }
    // Непрочитанные ответы поддержки: один на процесс (фон-опрос + кружок + оповещение).
    single { SupportUnreadTracker(androidContext(), get(), get()) }
    // Непрочитанные обращения пользователей для админа (SSH-опрос на экране).
    single { AdminUnreadTracker(androidContext(), get(), get()) }
    single { VkCallCreator() }

    viewModelOf(::ProxyViewModel)

    viewModelOf(::ServerViewModel)
    viewModelOf(::SettingsViewModel)
    viewModelOf(::ServerSetupViewModel)
    viewModelOf(::ShareViewModel)
    viewModelOf(::ImportViewModel)
    viewModelOf(::MyLinksViewModel)
    viewModelOf(::PayViewModel)
    viewModelOf(::AdminViewModel)
    viewModelOf(::StatsViewModel)
    viewModelOf(::SupportChatViewModel)
    viewModelOf(::AdminChatViewModel)
}
