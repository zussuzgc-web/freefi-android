package com.freeturn.app.data.control

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Типизированные data-пейлоады команд (поле `data` в [ControlResponse]).
 * Контракт с server-control: имена полей = ключи JSON (см. 80-cmd.sh).
 */

@Serializable
data class ProbeData(
    val installed: Boolean = false,
    val version: String? = null,
    @SerialName("bin_sha256") val binSha256: String? = null,
    val running: Boolean = false,
    val mode: String? = null,
    val obf: String? = null,
    /** Фактические -listen/-connect из run.args (есть и при остановленном сервере). */
    val listen: String? = null,
    val connect: String? = null,
    val runtime: String = "",
    val euid: Int = -1,
    val wg: WgInfo = WgInfo(),
    val virt: String = "",
    @SerialName("wg_kernel") val wgKernel: Boolean = false,
    val conflicts: Conflicts = Conflicts(),
)

@Serializable
data class WgInfo(
    val present: Boolean = false,
    val port: Int? = null,
)

@Serializable
data class Conflicts(
    val warp: Boolean = false,
    val x3ui: Boolean = false,
    val wgeasy: Boolean = false,
    val tailscale: Boolean = false,
    @SerialName("other_ifaces") val otherIfaces: List<String> = emptyList(),
)

@Serializable
data class InstallData(
    val stage: String = "ok",
    val bin: String = "",
    val version: String? = null,
    val runtime: String = "",
    @SerialName("needs_restart") val needsRestart: Boolean = false,
)

@Serializable
data class WgSetupData(
    val wg: WgSetupInfo = WgSetupInfo(),
    @SerialName("client_conf_b64") val clientConfB64: String? = null,
)

@Serializable
data class WgSetupInfo(
    val port: Int = 0,
    val existed: Boolean = false,
)

@Serializable
data class ShareInfoData(
    @SerialName("wg_backend") val wgBackend: Boolean = false,
    val mode: String = "",
    @SerialName("obf_profile") val obfProfile: String = "",
    @SerialName("obf_key") val obfKey: String = "",
    /** TCP-порт HTTP-statusd; 0 = не установлен/выключен. */
    @SerialName("status_port") val statusPort: Int = 0,
)

/** Ответ statusd-deploy: текущий порт HTTP-статуса (0 = не поднялся). */
@Serializable
data class StatusdDeployData(
    @SerialName("status_port") val statusPort: Int = 0,
)

@Serializable
data class ShareListData(
    val peers: List<PeerDto> = emptyList(),
    @SerialName("self_pub") val selfPub: String = "",
    val clients: List<ClientDto> = emptyList(),
)

@Serializable
data class PeerDto(
    val pub: String,
    @SerialName("name_b64") val nameB64: String? = null,
    val ip: String = "",
    /** Реальный публичный endpoint пира (адрес:порт последнего handshake), если известен. */
    val endpoint: String? = null,
    val hs: Long? = null,
    @SerialName("has_conf") val hasConf: Boolean = false,
    val consumed: Boolean = false,
    /** Epoch-секунды до конца подписки. null/0 = бессрочно. */
    val expires: Long? = null,
    /** true - срок наступил. */
    val expired: Boolean = false,
    /** client_id, привязанный к пиру (.cid-маппинг). */
    val cid: String? = null,
    /** Epoch-секунды создания пира (mtime .cid/conf на сервере). */
    val created: Long? = null,
    /** Epoch-секунды начала текущей сессии (трекинг на сервере). null = нет данных. */
    @SerialName("session_start") val sessionStartEpoch: Long? = null,
)

@Serializable
data class ClientDto(
    val id: String,
    @SerialName("name_b64") val nameB64: String? = null,
    val consumed: Boolean = false,
    val expires: Long? = null,
    val expired: Boolean = false,
)

@Serializable
data class PeerAddData(
    val peer: PeerRef = PeerRef(),
    @SerialName("client_id") val clientId: String = "",
    @SerialName("client_conf_b64") val clientConfB64: String = "",
)

@Serializable
data class PeerRef(
    val pub: String = "",
    val ip: String = "",
)

@Serializable
data class PeerConfData(
    @SerialName("client_id") val clientId: String = "",
    @SerialName("client_conf_b64") val clientConfB64: String = "",
)

@Serializable
data class AdminLoadData(
    @SerialName("admin_clients_b64") val adminClientsB64: String = "",
)

@Serializable
data class NoticeData(
    val enabled: Boolean = false,
    val text: String = "",
)

@Serializable
data class NoticeGetData(
    val notice: NoticeData? = null,
)

@Serializable
data class SupportListData(
    @SerialName("chats_b64") val chatsB64: String = "",
)

/** chat_b64 = null - чата ещё нет (пустая история), а не транспортный сбой. */
@Serializable
data class SupportReadData(
    @SerialName("chat_b64") val chatB64: String? = null,
)

@Serializable
data class SupportDeleteData(
    val removed: Boolean = false,
)

/** Сводка одного чата поддержки (в base64-JSON массиве support-list). */
@Serializable
data class SupportChatSummaryDto(
    @SerialName("install_id") val installId: String = "",
    val cid: String = "",
    val created: Long = 0L,
    val updated: Long = 0L,
    val n: Int = 0,
    /** Кто написал последнее сообщение ("user"/"admin"), для кружка админа. */
    @SerialName("last_from") val lastFrom: String = "",
    /** Текст последнего сообщения в base64 (превью в списке чатов). */
    val last_text: String = "",
)

@Serializable
data class SupportAttachmentDto(
    val id: String = "",
    val name: String = "",
    val mime: String = "",
    val size: Long = 0L,
)

/** Сообщение чата поддержки (в base64-JSON массиве support-read). */
@Serializable
data class SupportChatMessageDto(
    val t: Long = 0L,
    val from: String = "",
    val text: String = "",
    val attachment: SupportAttachmentDto? = null,
)

/** Файл чата целиком (support-read отдаёт b64 всего объекта). */
@Serializable
data class SupportChatDto(
    @SerialName("install_id") val installId: String = "",
    val cid: String = "",
    val messages: List<SupportChatMessageDto> = emptyList(),
)

@Serializable
data class UninstallData(
    @SerialName("dry_run") val dryRun: Boolean = false,
    val removed: UninstallRemoved = UninstallRemoved(),
    @SerialName("wg_pkg_removed") val wgPkgRemoved: Boolean = false,
    /** Что НЕ тронули (чужой WG, ip_forward, общий пакет) - для пояснения в UI. */
    val kept: List<String> = emptyList(),
)

@Serializable
data class UninstallRemoved(
    val binary: Boolean = false,
    val unit: Boolean = false,
    @SerialName("wg_iface") val wgIface: Boolean = false,
    val prefix: Boolean = false,
    val sysctl: Boolean = false,
    val ufw: Boolean = false,
    @SerialName("legacy_unit") val legacyUnit: Boolean = false,
)
