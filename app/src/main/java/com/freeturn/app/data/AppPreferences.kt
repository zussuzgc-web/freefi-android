package com.freeturn.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.freeturn.app.data.backup.BackupData
import com.freeturn.app.data.config.ClientConfig
import com.freeturn.app.data.config.ClientId
import com.freeturn.app.data.config.SshConfig
import com.freeturn.app.data.server.Server
import com.freeturn.app.data.server.ServerJson
import com.freeturn.app.data.server.ServerOpts
import com.freeturn.app.data.server.ServersSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.util.UUID

// Битый файл переживаем с дефолтами: чтение/запись на пути старта туннеля
// (ownClientId, оркестратор) не должны ронять процесс.
private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "app_prefs",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

/** Плашка обновления, отложенная пользователем: версия и момент отложения. */
data class UpdateDismissal(val version: String, val atMillis: Long)

/**
 * Незавершённый платёжный заказ: приложение могло умереть во время оплаты.
 * При следующем входе на вкладку «Оплата» его состояние дотягивается через
 * /pay/status; null - активного заказа нет.
 */
data class PayPendingOrder(
    val orderId: String,
    /** second factor заказа для /pay/status; null - заказ старого формата. */
    val cid: String?,
    /** "new" - резюмится (новая ссылка), "extend" - стирался без резюма. */
    val type: String,
    val createdAtMillis: Long,
    /** install_id покупателя (new) - имя купленного сервера до оплаты под ним. */
    val installId: String? = null
)

/** Токен ВК, полученный через OAuth WebView: значение и момент получения. */
data class VkAuth(
    val token: String,
    val obtainedAt: Long,
    /** vk_id из того же redirect-фрагмента (цифры); пусто - redirect его не дал. */
    val userId: String = ""
)

class AppPreferences(context: Context) : com.freeturn.app.domain.share.MyLinkPrefs {
    private val context = context.applicationContext

    private val json = Json { ignoreUnknownKeys = true }

    companion object {
        val DYNAMIC_THEME = booleanPreferencesKey("dynamic_theme")
        /** ARGB выбранного цвета приложения (0 = стандартная схема). */
        val ACCENT_COLOR = intPreferencesKey("accent_color")
        /** ARGB выбранного цвета фона приложения (0 = стандартный фон). */
        val BACKGROUND_COLOR = intPreferencesKey("background_color")
        val NERD_MODE = booleanPreferencesKey("nerd_mode")
        val PRIVACY_MODE = booleanPreferencesKey("privacy_mode")
        val SEASONAL_DECOR = booleanPreferencesKey("seasonal_decor")
        /** Серверный флаг декора (GET /decor на статус-дэмоне); нет ответа - true. */
        val DECOR_REMOTE = booleanPreferencesKey("decor_remote")

        val HOME_WALLPAPER_SCRIM = booleanPreferencesKey("home_wallpaper_scrim")

        val HOME_WALLPAPER_LIGHT = booleanPreferencesKey("home_wallpaper_light")

        val HOME_WALLPAPER_BLUR = booleanPreferencesKey("home_wallpaper_blur")

        /** Случайный фон: включён режим и выбранная через SAF папка (tree URI). */
        val WALLPAPER_RANDOM = booleanPreferencesKey("wallpaper_random")
        val WALLPAPER_RANDOM_FOLDER = stringPreferencesKey("wallpaper_random_folder")

        /** Режим вписывания фона в экран (id WallpaperFit). */
        val WALLPAPER_FIT = stringPreferencesKey("wallpaper_fit")

        /** Звук видеофона: по умолчанию выключен (фон тихий). */
        val WALLPAPER_VIDEO_SOUND = booleanPreferencesKey("wallpaper_video_sound")

        val SUBS_REMIND_3 = booleanPreferencesKey("subs_remind_3")

        val SUBS_REMIND_1 = booleanPreferencesKey("subs_remind_1")

        /** Год, за который новогоднее поздравление уже показано (см. NewYearNotifier). */
        val NEW_YEAR_SHOWN_YEAR = intPreferencesKey("newyear_shown_year")

        val TG_SUBSCRIBE_SHOWN = booleanPreferencesKey("tg_subscribe_shown")
        val SUPPRESS_UPDATE_PROMPT = booleanPreferencesKey("suppress_update_prompt")
        val UPDATE_DISMISSED_VERSION = stringPreferencesKey("update_dismissed_version")
        val UPDATE_DISMISSED_AT = longPreferencesKey("update_dismissed_at")
        /** Хэш текста объявления, скрытого пользователем (см. NoticeRepository). */
        val NOTICE_DISMISSED_HASH = intPreferencesKey("notice_dismissed_hash")
        /** Хэш последнего объявления, про которое уже кричали системной нотификацией. */
        val NOTICE_ANNOUNCED_HASH = intPreferencesKey("notice_announced_hash")
        val SUPPRESS_TG_PROMPT = booleanPreferencesKey("suppress_tg_prompt")
        val BATTERY_PROMPT_SHOWN = booleanPreferencesKey("battery_prompt_shown")
        val HOTSPOT_PROXY = booleanPreferencesKey("hotspot_proxy")
        val SERVERS_JSON = stringPreferencesKey("servers_json")
        val ACTIVE_SERVER_ID = stringPreferencesKey("active_server_id")
        val OWN_CLIENT_ID = stringPreferencesKey("own_client_id")
        val DEVICE_ID = stringPreferencesKey("device_id")
        /** Кастомер-key для Platega metadata при покупке новых подписок; один на установку. */
        val PAY_INSTALL_ID = stringPreferencesKey("pay_install_id")
        /** Незавершённый платёжный заказ (см. [PayPendingOrder]). */
        val PAY_PENDING_ORDER_ID = stringPreferencesKey("pay_pending_order_id")
        val PAY_PENDING_ORDER_CID = stringPreferencesKey("pay_pending_order_cid")
        val PAY_PENDING_TYPE = stringPreferencesKey("pay_pending_type")
        val PAY_PENDING_CREATED = longPreferencesKey("pay_pending_created")
        val PAY_PENDING_INSTALL = stringPreferencesKey("pay_pending_install")
        /** Адрес чата поддержки ("host:port"), где лежит переписка. */
        val CHAT_ENDPOINT = stringPreferencesKey("chat_endpoint")
        /** t последнего сообщения админа, виденного пользователем (непрочитанный кружок). */
        val CHAT_LAST_SEEN = longPreferencesKey("chat_last_seen")
        /** JSON-карта "<serverId>/<installId>" -> t, до которого админ чат видел. */
        val ADMIN_CHAT_SEEN = stringPreferencesKey("admin_chat_seen")
        val PROXY_DESIRED = booleanPreferencesKey("proxy_desired")
        val AUTO_CONNECT = booleanPreferencesKey("auto_connect")
        val CLEAN_EXIT = booleanPreferencesKey("clean_exit")
        /** Токен ВК для авторизованного режима ядра; хранится только на устройстве. */
        val VK_USER_TOKEN = stringPreferencesKey("vk_user_token")
        val VK_USER_TOKEN_AT = longPreferencesKey("vk_user_token_at")
        /** vk_id пользователя из OAuth redirect (цифры); нужен «Моим ссылкам». */
        val VK_USER_ID = stringPreferencesKey("vk_user_id")
        /** Ядро вернуло AUTH_EXPIRED: следующий старт требует ручного входа. */
        val VK_AUTH_EXPIRED = booleanPreferencesKey("vk_auth_expired")
        /** Последняя тихая попытка обновить токен (backoff: не чаще раза в 15 минут). */
        val VK_SILENT_TRY_AT = longPreferencesKey("vk_silent_try_at")
        /** Разовый алерт о протухшей авторизации уже показан (см. ProxyNotifier). */
        val VK_AUTH_NOTIF_SHOWN = booleanPreferencesKey("vk_auth_notif_shown")
        /** Пара "(cid,endpoint)" последнего удачного bind ссылки к ВК (см. LinkBinder). */
        val MY_BIND_LAST = stringPreferencesKey("my_bind_last")
    }

    // Намерение пользователя переживает смерть процесса, поэтому пишется своим scope:
    // STOP гасит сервис вместе с его корутинами раньше, чем dataStore успевает записать.
    // Параллелизм 1: пул IO раскидал бы быструю пару START->STOP по разным потокам, и
    // на диске мог остаться true - прокси поднимался бы сам после выключения.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val desiredScope =
        CoroutineScope(Dispatchers.IO.limitedParallelism(1) + SupervisorJob())

    private fun <T> prefFlow(transform: (Preferences) -> T): Flow<T> =
        context.dataStore.data
            .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
            .map(transform)

    val serversSnapshot: Flow<ServersSnapshot> = prefFlow { prefs ->
        ServersSnapshot(
            list = ServerJson.decodeList(prefs[SERVERS_JSON]),
            activeId = prefs[ACTIVE_SERVER_ID]?.takeIf { it.isNotBlank() },
            loaded = true
        )
    }

    // Производные от serversSnapshot: их читает рантайм (ProxyService, оркестратор,
    // SSH). Без активного сервера отдают дефолты - запускать в этом случае нечего.

    private val activeServerFlow: Flow<Server?> =
        serversSnapshot.map { it.active }.distinctUntilChanged()

    val sshConfigFlow: Flow<SshConfig> =
        activeServerFlow.map { it?.ssh ?: SshConfig() }.distinctUntilChanged()

    val clientConfigFlow: Flow<ClientConfig> =
        activeServerFlow.map { it?.client ?: ClientConfig() }.distinctUntilChanged()

    val proxyListenFlow: Flow<String> =
        activeServerFlow.map { it?.proxyListen ?: "0.0.0.0:56000" }.distinctUntilChanged()

    val proxyConnectFlow: Flow<String> =
        activeServerFlow.map { it?.proxyConnect ?: "127.0.0.1:40537" }.distinctUntilChanged()

    val serverOptsFlow: Flow<ServerOpts> =
        activeServerFlow.map { it?.opts ?: ServerOpts() }.distinctUntilChanged()

    val dynamicThemeFlow: Flow<Boolean> = prefFlow { prefs -> prefs[DYNAMIC_THEME] ?: true }

    val accentColorFlow: Flow<Int> = prefFlow { prefs -> prefs[ACCENT_COLOR] ?: 0 }

    val backgroundColorFlow: Flow<Int> = prefFlow { prefs -> prefs[BACKGROUND_COLOR] ?: 0 }

    val nerdModeFlow: Flow<Boolean> = prefFlow { prefs -> prefs[NERD_MODE] ?: true }

    val privacyModeFlow: Flow<Boolean> = prefFlow { prefs -> prefs[PRIVACY_MODE] ?: false }

    // Сезонное оформление главного экрана. По умолчанию включено: это часть облика
    // приложения, а не сюрприз - выключают его те, кому мешает.
    val seasonalDecorFlow: Flow<Boolean> = prefFlow { prefs -> prefs[SEASONAL_DECOR] ?: true }

    // Серверный флаг декора: кэш последнего ответа /decor, по умолчанию включён.
    val decorRemoteFlow: Flow<Boolean> = prefFlow { prefs -> prefs[DECOR_REMOTE] ?: true }

    // Затемнение поверх фона: включено по умолчанию (читаемость), отключают
    // те, кто хочет полное изображение.
    val homeWallpaperScrimFlow: Flow<Boolean> = prefFlow { prefs -> prefs[HOME_WALLPAPER_SCRIM] ?: true }

    suspend fun setHomeWallpaperScrim(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[HOME_WALLPAPER_SCRIM] = enabled }
    }

    // Опции фона: светлая вуаль и размытие (по умолчанию выключены).
    val homeWallpaperLightFlow: Flow<Boolean> = prefFlow { prefs -> prefs[HOME_WALLPAPER_LIGHT] ?: false }
    val homeWallpaperBlurFlow: Flow<Boolean> = prefFlow { prefs -> prefs[HOME_WALLPAPER_BLUR] ?: false }

    suspend fun setHomeWallpaperLight(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[HOME_WALLPAPER_LIGHT] = enabled }
    }

    suspend fun setHomeWallpaperBlur(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[HOME_WALLPAPER_BLUR] = enabled }
    }

    // Случайный фон из папки: носятся флаг и tree URI выбранного каталога.
    val wallpaperRandomFlow: Flow<Boolean> = prefFlow { prefs -> prefs[WALLPAPER_RANDOM] ?: false }
    val wallpaperRandomFolderFlow: Flow<String?> = prefFlow { prefs -> prefs[WALLPAPER_RANDOM_FOLDER] }

    suspend fun setWallpaperRandom(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[WALLPAPER_RANDOM] = enabled }
    }

    suspend fun setWallpaperRandomFolder(uri: String?) {
        context.dataStore.edit { prefs ->
            if (uri == null) prefs.remove(WALLPAPER_RANDOM_FOLDER) else prefs[WALLPAPER_RANDOM_FOLDER] = uri
        }
    }

    // Режим вписывания фона: id строки (stretch/crop/contain), дефолт - crop.
    val wallpaperFitFlow: Flow<String> = prefFlow { prefs -> prefs[WALLPAPER_FIT] ?: "crop" }

    suspend fun setWallpaperFit(id: String) {
        context.dataStore.edit { prefs -> prefs[WALLPAPER_FIT] = id }
    }

    // Звук видеофона: вкл/выкл.
    val wallpaperVideoSoundFlow: Flow<Boolean> = prefFlow { prefs -> prefs[WALLPAPER_VIDEO_SOUND] ?: false }

    suspend fun setWallpaperVideoSound(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[WALLPAPER_VIDEO_SOUND] = enabled }
    }

    // Разовые напоминания о подписке (за 3 дня и за 1 день).
    val remind3ShownFlow: Flow<Boolean> = prefFlow { prefs -> prefs[SUBS_REMIND_3] ?: false }
    val remind1ShownFlow: Flow<Boolean> = prefFlow { prefs -> prefs[SUBS_REMIND_1] ?: false }

    suspend fun setRemind3Shown(shown: Boolean) {
        context.dataStore.edit { prefs -> prefs[SUBS_REMIND_3] = shown }
    }

    suspend fun setRemind1Shown(shown: Boolean) {
        context.dataStore.edit { prefs -> prefs[SUBS_REMIND_1] = shown }
    }

    // Новогоднее поздравление: год, в котором оно уже приходило.
    val newYearShownYearFlow: Flow<Int> = prefFlow { prefs -> prefs[NEW_YEAR_SHOWN_YEAR] ?: 0 }

    suspend fun setNewYearShownYear(year: Int) {
        context.dataStore.edit { prefs -> prefs[NEW_YEAR_SHOWN_YEAR] = year }
    }

    // Раздача туннеля по SOCKS5 наружу. Работает только в WG-режиме: без tun сокеты
    // сервера уходят напрямую, и клиенты хотспота получили бы канал мимо туннеля.
    val hotspotProxyEnabledFlow: Flow<Boolean> = prefFlow { prefs -> prefs[HOTSPOT_PROXY] ?: false }

    val tgSubscribeShownFlow: Flow<Boolean> = prefFlow { prefs -> prefs[TG_SUBSCRIBE_SHOWN] ?: false }

    val suppressUpdatePromptFlow: Flow<Boolean> = prefFlow { prefs -> prefs[SUPPRESS_UPDATE_PROMPT] ?: false }

    // Отложенная плашка обновления: null - пользователь ничего не откладывал.
    val updateDismissalFlow: Flow<UpdateDismissal?> = prefFlow { prefs ->
        UpdateDismissal(
            version = prefs[UPDATE_DISMISSED_VERSION] ?: return@prefFlow null,
            atMillis = prefs[UPDATE_DISMISSED_AT] ?: return@prefFlow null
        )
    }

    val suppressTgPromptFlow: Flow<Boolean> = prefFlow { prefs -> prefs[SUPPRESS_TG_PROMPT] ?: false }

    // Один раз за установку: на MIUI/HyperOS isIgnoringBatteryOptimizations остаётся false
    // даже после "не ограничивать" - без флага диалог всплывал бы каждый запуск.
    val batteryPromptShownFlow: Flow<Boolean> = prefFlow { prefs -> prefs[BATTERY_PROMPT_SHOWN] ?: false }

    // "Прокси должен работать" по последней команде пользователя. Живое состояние сессии -
    // в ProxyStore; здесь только намерение, по которому её восстанавливают после убийства.
    val proxyDesiredFlow: Flow<Boolean> = prefFlow { prefs -> prefs[PROXY_DESIRED] ?: false }

    // Восстановление убитой сессии при открытии окна. По умолчанию выключено: намерение
    // переживает и смерть процесса, и перезагрузку, поэтому без явного согласия открытие
    // приложения поднимало VPN, которого пользователь не просил (и отбирало tun у чужого).
    val autoConnectFlow: Flow<Boolean> = prefFlow { prefs -> prefs[AUTO_CONNECT] ?: false }

    /** Не suspend: зовётся с путей, где вызывающий вот-вот умрёт (см. [desiredScope]). */
    fun setProxyDesired(desired: Boolean) {
        desiredScope.launch {
            context.dataStore.edit { prefs -> prefs[PROXY_DESIRED] = desired }
        }
    }

    // false на старте сессии, true при штатной остановке: если процесс убит системой,
    // до записи true дело не доходит, и следующий запуск это увидит.
    val cleanExitFlow: Flow<Boolean> = prefFlow { prefs -> prefs[CLEAN_EXIT] ?: true }

    /** Не suspend по той же причине, что и [setProxyDesired]. */
    fun setCleanExit(clean: Boolean) {
        desiredScope.launch {
            context.dataStore.edit { prefs -> prefs[CLEAN_EXIT] = clean }
        }
    }

    // Токен ВК: OAuth-токен живёт сутки, получен WebView'ом и хранится только здесь.
    // В ServerJson (сохранение профиля, бэкап) и ссылки он намеренно не пишется.

    /** null - токена нет (нужен вход в ВК). */
    val vkAuthFlow: Flow<VkAuth?> = prefFlow { prefs ->
        val token = prefs[VK_USER_TOKEN]?.takeIf { it.isNotBlank() } ?: return@prefFlow null
        VkAuth(token, prefs[VK_USER_TOKEN_AT] ?: 0L, prefs[VK_USER_ID].orEmpty())
    }

    suspend fun vkAuth(): VkAuth? = vkAuthFlow.first()

    /**
     * Токен и vk_id сохраняются одной транзакцией: оба приходят из одного
     * OAuth redirect. vk_id может отсутствовать в redirect'е - тогда
     * сохранённый раньше не затирается.
     */
    suspend fun saveVkAuth(token: String, userId: String?) {
        context.dataStore.edit { prefs ->
            prefs[VK_USER_TOKEN] = token
            prefs[VK_USER_TOKEN_AT] = System.currentTimeMillis()
            if (!userId.isNullOrBlank()) prefs[VK_USER_ID] = userId.trim()
            // Новый токен гасит признак протухшего: вход уже пройден заново.
            prefs.remove(VK_AUTH_EXPIRED)
            // Ручной вход засеял сессию в куках WebView: тихий путь должен
            // получить шанс сразу, а не после истечения backoff'а.
            prefs.remove(VK_SILENT_TRY_AT)
            // Новый вход снимает и дедуп алерта: следующая протухшая авторизация
            // (через сутки) снова покажет уведомление.
            prefs.remove(VK_AUTH_NOTIF_SHOWN)
        }
    }

    suspend fun vkAuthExpired(): Boolean = prefFlow { it[VK_AUTH_EXPIRED] ?: false }.first()

    suspend fun markVkAuthExpired() {
        context.dataStore.edit { prefs -> prefs[VK_AUTH_EXPIRED] = true }
    }

    suspend fun vkAuthNotifShown(): Boolean = prefFlow { it[VK_AUTH_NOTIF_SHOWN] ?: false }.first()

    suspend fun markVkAuthNotifShown() {
        context.dataStore.edit { prefs -> prefs[VK_AUTH_NOTIF_SHOWN] = true }
    }

    suspend fun clearVkAuthNotifShown() {
        context.dataStore.edit { prefs -> prefs.remove(VK_AUTH_NOTIF_SHOWN) }
    }

    suspend fun vkSilentTryAt(): Long = prefFlow { it[VK_SILENT_TRY_AT] ?: 0L }.first()

    suspend fun setVkSilentTryAt(at: Long) {
        context.dataStore.edit { prefs -> prefs[VK_SILENT_TRY_AT] = at }
    }

    /** Копия конфига активного сервера с токеном из этого хранилища (см. [ClientConfig.vkUserToken]). */
    suspend fun withVkAuth(cfg: ClientConfig): ClientConfig {
        val auth = vkAuth() ?: return cfg
        return cfg.copy(vkUserToken = auth.token, vkUserTokenAt = auth.obtainedAt)
    }

    // Каждая операция - одна транзакция dataStore.edit: атомарный read-modify-write,
    // параллельные записи не теряются и не оставляют активный id без сервера.
    // Неразборчивый список не перезаписываем вовсе - иначе правка любого поля или
    // добавление нового сервера стирали весь сохранённый профиль разом.

    private fun Preferences.serversForWrite(): List<Server>? =
        ServerJson.decodeListOrNull(this[SERVERS_JSON])

    suspend fun updateServer(id: String, transform: (Server) -> Server): Boolean {
        var changed = false
        context.dataStore.edit { prefs ->
            val list = prefs.serversForWrite() ?: return@edit
            val updated = list.map { if (it.id == id) transform(it) else it }
            changed = updated != list
            if (changed) prefs[SERVERS_JSON] = ServerJson.encodeList(updated)
        }
        return changed
    }

    suspend fun updateActiveServer(transform: (Server) -> Server): Boolean {
        var changed = false
        context.dataStore.edit { prefs ->
            val activeId = prefs[ACTIVE_SERVER_ID]?.takeIf { it.isNotBlank() } ?: return@edit
            val list = prefs.serversForWrite() ?: return@edit
            val updated = list.map { if (it.id == activeId) transform(it) else it }
            changed = updated != list
            if (changed) prefs[SERVERS_JSON] = ServerJson.encodeList(updated)
        }
        return changed
    }

    suspend fun addServer(server: Server, activate: Boolean = false): String? {
        var added: String? = null
        context.dataStore.edit { prefs ->
            val list = prefs.serversForWrite() ?: return@edit
            val base = server.name.trim().ifBlank { Server.FALLBACK_NAME }
            val named = server.copy(name = uniqueServerName(base, list))
            prefs[SERVERS_JSON] = ServerJson.encodeList(list + named)
            if (activate || list.isEmpty()) prefs[ACTIVE_SERVER_ID] = named.id
            added = named.id
        }
        return added
    }

    suspend fun renameServer(id: String, name: String) {
        context.dataStore.edit { prefs ->
            val list = prefs.serversForWrite() ?: return@edit
            val target = list.firstOrNull { it.id == id } ?: return@edit
            val unique = uniqueServerName(name.trim().ifBlank { target.name }, list, excludingId = id)
            if (unique == target.name) return@edit
            prefs[SERVERS_JSON] =
                ServerJson.encodeList(list.map { if (it.id == id) it.copy(name = unique) else it })
        }
    }

    suspend fun deleteServer(id: String) {
        context.dataStore.edit { prefs ->
            val list = prefs.serversForWrite() ?: return@edit
            val remaining = list.filterNot { it.id == id }
            if (remaining.size == list.size) return@edit
            prefs[SERVERS_JSON] = ServerJson.encodeList(remaining)
            if (prefs[ACTIVE_SERVER_ID] == id) {
                val next = remaining.firstOrNull()
                if (next == null) prefs.remove(ACTIVE_SERVER_ID)
                else prefs[ACTIVE_SERVER_ID] = next.id
            }
        }
    }

    suspend fun setActiveServerId(id: String?) {
        context.dataStore.edit { prefs ->
            if (id == null) prefs.remove(ACTIVE_SERVER_ID)
            else prefs[ACTIVE_SERVER_ID] = id
        }
    }

    private fun uniqueServerName(base: String, existing: List<Server>, excludingId: String? = null): String {
        val taken = existing
            .filter { it.id != excludingId }
            .map { it.name.trim().lowercase() }
            .toSet()
        if (base.lowercase() !in taken) return base
        var i = 2
        while ("$base ($i)".lowercase() in taken) i++
        return "$base ($i)"
    }

    suspend fun saveSshConfig(config: SshConfig) {
        updateActiveServer { it.copy(ssh = config) }
    }

    suspend fun saveSshFingerprint(fingerprint: String) {
        updateActiveServer { it.copy(ssh = it.ssh.copy(hostFingerprint = fingerprint)) }
    }

    suspend fun saveSshRootMode(mode: String) {
        updateActiveServer { it.copy(ssh = it.ssh.copy(rootMode = mode)) }
    }

    suspend fun setDynamicTheme(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[DYNAMIC_THEME] = enabled }
    }

    suspend fun setAccentColor(argb: Int) {
        context.dataStore.edit { prefs -> prefs[ACCENT_COLOR] = argb }
    }

    suspend fun setBackgroundColor(argb: Int) {
        context.dataStore.edit { prefs -> prefs[BACKGROUND_COLOR] = argb }
    }

    suspend fun setNerdMode(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[NERD_MODE] = enabled }
    }

    suspend fun setPrivacyMode(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[PRIVACY_MODE] = enabled }
    }

    suspend fun setSeasonalDecor(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[SEASONAL_DECOR] = enabled }
    }

    suspend fun setDecorRemote(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[DECOR_REMOTE] = enabled }
    }

    suspend fun setAutoConnect(enabled: Boolean) {
        context.dataStore.edit { it[AUTO_CONNECT] = enabled }
    }

    suspend fun setHotspotProxyEnabled(enabled: Boolean) {
        context.dataStore.edit { it[HOTSPOT_PROXY] = enabled }
    }

    suspend fun setTgSubscribeShown() {
        context.dataStore.edit { prefs -> prefs[TG_SUBSCRIBE_SHOWN] = true }
    }

    suspend fun setSuppressUpdatePrompt(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[SUPPRESS_UPDATE_PROMPT] = enabled }
    }

    /** Запомнить, что пользователь отложил плашку обновления [version]. */
    suspend fun snoozeUpdatePrompt(version: String) {
        context.dataStore.edit { prefs ->
            prefs[UPDATE_DISMISSED_VERSION] = version
            prefs[UPDATE_DISMISSED_AT] = System.currentTimeMillis()
        }
    }

    suspend fun setSuppressTgPrompt(enabled: Boolean) {
        context.dataStore.edit { prefs -> prefs[SUPPRESS_TG_PROMPT] = enabled }
    }

    suspend fun setBatteryPromptShown() {
        context.dataStore.edit { prefs -> prefs[BATTERY_PROMPT_SHOWN] = true }
    }

    suspend fun ownClientId(): String {
        val cur = prefFlow { it[OWN_CLIENT_ID] }.first()
        if (cur != null && ClientId.isValid(cur)) return cur
        var id = ""
        context.dataStore.edit { prefs ->
            val existing = prefs[OWN_CLIENT_ID]
            id = if (existing != null && ClientId.isValid(existing)) existing
            else ClientId.generate().also { prefs[OWN_CLIENT_ID] = it }
        }
        return id
    }

    /**
     * Стабильный токен установки: один на всё время жизни инсталляции, переживает
     * обновления и сброс настроек сервера. Сервер отличает по нему устройства на
     * одной ссылке: только потоки с родным токеном устройства получают доступ.
     */
    suspend fun deviceId(): String {
        val cur = prefFlow { it[DEVICE_ID] }.first()
        if (!cur.isNullOrBlank()) return cur
        var id = ""
        context.dataStore.edit { prefs ->
            val existing = prefs[DEVICE_ID]
            id = if (existing.isNullOrBlank()) UUID.randomUUID().toString().also { prefs[DEVICE_ID] = it }
            else existing
        }
        return id
    }

    /** Стабильный id инсталляции для платежей (Platega metadata): создаётся один раз. */
    suspend fun payInstallId(): String {
        val cur = prefFlow { it[PAY_INSTALL_ID] }.first()
        if (!cur.isNullOrBlank()) return cur
        var id = ""
        context.dataStore.edit { prefs ->
            val existing = prefs[PAY_INSTALL_ID]
            id = if (existing.isNullOrBlank()) UUID.randomUUID().toString().also { prefs[PAY_INSTALL_ID] = it }
            else existing
        }
        return id
    }

    /** Хэш вручную скрытого объявления: тот же текст больше не показывать. */
    suspend fun noticeDismissedHash(): Int = prefFlow { it[NOTICE_DISMISSED_HASH] ?: 0 }.first()

    suspend fun dismissNotice(hash: Int) {
        context.dataStore.edit { prefs -> prefs[NOTICE_DISMISSED_HASH] = hash }
    }

    /** Хэш последнего объявления, для которого уже посылалось системное оповещение. */
    suspend fun noticeAnnouncedHash(): Int = prefFlow { it[NOTICE_ANNOUNCED_HASH] ?: 0 }.first()

    suspend fun setNoticeAnnouncedHash(hash: Int) {
        context.dataStore.edit { prefs -> prefs[NOTICE_ANNOUNCED_HASH] = hash }
    }

    // Незавершённый заказ пишется одной транзакцией edit: запись случилась или не
    // случилась целиком, рваных pending не остаётся. Читается той же prefFlow, что
    // и остальные ключи.

    /** Активный незавершённый заказ, null - его нет. */
    suspend fun payPendingOrder(): PayPendingOrder? {
        val prefs = prefFlow { it }.first()
        val orderId = prefs[PAY_PENDING_ORDER_ID]?.takeIf { it.isNotBlank() } ?: return null
        return PayPendingOrder(
            orderId = orderId,
            cid = prefs[PAY_PENDING_ORDER_CID]?.takeIf { it.isNotBlank() },
            type = prefs[PAY_PENDING_TYPE] ?: "extend",
            createdAtMillis = prefs[PAY_PENDING_CREATED] ?: 0L,
            installId = prefs[PAY_PENDING_INSTALL]?.takeIf { it.isNotBlank() }
        )
    }

    suspend fun savePendingOrder(orderId: String, cid: String?, type: String, installId: String? = null) {
        context.dataStore.edit { prefs ->
            prefs[PAY_PENDING_ORDER_ID] = orderId
            if (cid.isNullOrBlank()) prefs.remove(PAY_PENDING_ORDER_CID)
            else prefs[PAY_PENDING_ORDER_CID] = cid
            prefs[PAY_PENDING_TYPE] = type
            prefs[PAY_PENDING_CREATED] = System.currentTimeMillis()
            if (installId.isNullOrBlank()) prefs.remove(PAY_PENDING_INSTALL)
            else prefs[PAY_PENDING_INSTALL] = installId
        }
    }

    suspend fun clearPendingOrder() {
        context.dataStore.edit { prefs ->
            prefs.remove(PAY_PENDING_ORDER_ID)
            prefs.remove(PAY_PENDING_ORDER_CID)
            prefs.remove(PAY_PENDING_TYPE)
            prefs.remove(PAY_PENDING_CREATED)
            prefs.remove(PAY_PENDING_INSTALL)
        }
    }

    // Чат поддержки: основной и запасные адреса задаются в сборке
    // (BuildConfig.CHAT_HOST, см. ChatHost); здесь закрепляется адрес,
    // на котором лежит переписка.

    /** Адрес чата поддержки "host:port"; null - ещё не закреплён. */
    suspend fun chatEndpoint(): String? =
        prefFlow { it[CHAT_ENDPOINT]?.takeIf { v -> v.isNotBlank() } }.first()

    suspend fun setChatEndpoint(endpoint: String) {
        context.dataStore.edit { it[CHAT_ENDPOINT] = endpoint }
    }

    /** t последнего сообщения админа, виденного пользователем; 0 - ничего не видено. */
    suspend fun chatLastSeen(): Long = prefFlow { it[CHAT_LAST_SEEN] ?: 0L }.first()

    suspend fun setChatLastSeen(t: Long) {
        context.dataStore.edit { it[CHAT_LAST_SEEN] = t }
    }

    /** Прочитан ли админом чат "<serverId>/<installId>" (t последнего виденного сообщения). */
    suspend fun adminChatSeen(): Map<String, Long> = try {
        val raw = prefFlow { it[ADMIN_CHAT_SEEN] }.first().orEmpty()
        if (raw.isBlank()) emptyMap()
        else json.decodeFromString<Map<String, Long>>(raw)
    } catch (_: Exception) {
        emptyMap()
    }

    suspend fun setAdminChatSeen(seen: Map<String, Long>) {
        context.dataStore.edit { it[ADMIN_CHAT_SEEN] = json.encodeToString(seen) }
    }

    // Закрепление ссылок за ВК-аккаунтом (MyLinks/LinkBinder): vk_id, активный
    // сервер и отметка последнего удачного bind - идемпотентность по отпечатку.

    override suspend fun vkUserId(): String? =
        prefFlow { it[VK_USER_ID]?.takeIf { v -> v.isNotBlank() } }.first()

    override suspend fun activeServer(): Server? = serversSnapshot.first().active

    override suspend fun lastBound(): String? =
        prefFlow { it[MY_BIND_LAST]?.takeIf { v -> v.isNotBlank() } }.first()

    override suspend fun markLastBound(key: String) {
        context.dataStore.edit { it[MY_BIND_LAST] = key }
    }

    suspend fun resetAll() {
        context.dataStore.edit { it.clear() }
    }

    suspend fun exportData(): BackupData {
        val snap = serversSnapshot.first()
        return BackupData(
            servers = snap.list,
            activeId = snap.activeId,
            ownClientId = ownClientId(),
            dynamicTheme = dynamicThemeFlow.first(),
            accentColor = accentColorFlow.first(),
            backgroundColor = backgroundColorFlow.first(),
            nerdMode = nerdModeFlow.first(),
            privacyMode = privacyModeFlow.first(),
            seasonalDecor = seasonalDecorFlow.first(),
            autoConnect = autoConnectFlow.first(),
            hotspotProxy = hotspotProxyEnabledFlow.first(),
            suppressUpdatePrompt = suppressUpdatePromptFlow.first(),
            suppressTgPrompt = suppressTgPromptFlow.first()
        )
    }

    /**
     * Восстанавливает профиль целиком: чистит DataStore и пишет содержимое бэкапа одной
     * транзакцией. Частичное слияние недопустимо - личность (own client-id) поверх непустого
     * профиля не применялась бы, и ядро уходило бы на сервер с чужим cid (allowlist рвёт
     * сессию сразу после DTLS-хендшейка). Возвращает число восстановленных серверов.
     *
     * Одноразовые флаги подсказок (батарея, TG) не в бэкапе - они про установку, не про
     * профиль, и сбрасываются вместе со всем остальным.
     */
    suspend fun restoreBackup(data: BackupData): Int {
        context.dataStore.edit { prefs ->
            prefs.clear()
            prefs[SERVERS_JSON] = ServerJson.encodeList(data.servers)
            val active = data.activeId?.takeIf { id -> data.servers.any { it.id == id } }
                ?: data.servers.firstOrNull()?.id
            active?.let { prefs[ACTIVE_SERVER_ID] = it }
            prefs[OWN_CLIENT_ID] = data.ownClientId
            prefs[DYNAMIC_THEME] = data.dynamicTheme
            prefs[ACCENT_COLOR] = data.accentColor
            prefs[BACKGROUND_COLOR] = data.backgroundColor
            prefs[NERD_MODE] = data.nerdMode
            prefs[PRIVACY_MODE] = data.privacyMode
            prefs[SEASONAL_DECOR] = data.seasonalDecor
            prefs[AUTO_CONNECT] = data.autoConnect
            prefs[HOTSPOT_PROXY] = data.hotspotProxy
            prefs[SUPPRESS_UPDATE_PROMPT] = data.suppressUpdatePrompt
            prefs[SUPPRESS_TG_PROMPT] = data.suppressTgPrompt
        }
        return data.servers.size
    }
}
