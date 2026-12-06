package com.freeturn.app.domain.proxy

/** Стадия сессии. Idle/Starting ставит приложение, остальное приходит от ядра. */
enum class ProxyPhase { Idle, Starting, Connecting, Connected, Captcha, Error }

/**
 * Всё, что показывает UI про прокси, одним снимком: расходиться нечему.
 *
 * [captchaId] меняется на каждую новую капчу - по нему пересоздаётся WebView,
 * когда ядро повторно выдаёт тот же URL.
 */
data class ProxyStatus(
    val phase: ProxyPhase = ProxyPhase.Idle,
    val active: Int = 0,
    val total: Int = 0,
    val rxRate: Long = 0,
    val txRate: Long = 0,
    val tunnelUp: Boolean = false,
    val connectedSince: Long? = null,
    val error: String = "",
    val captchaUrl: String = "",
    val captchaId: Long = 0,
    /** Ядро упёрлось в квоту TURN VK (486): соединений в нуле - сказать об этом честно. */
    val quotaStuck: Boolean = false,
) {
    /** Прокси запущен или запускается - настройки подключения трогать нельзя. */
    val busy: Boolean get() = phase != ProxyPhase.Idle && phase != ProxyPhase.Error

    /** Ошибка ссылки на звонок ВК: нет ссылки или старая больше не ведёт в комнату. */
    val missingCallLink: Boolean get() = error.contains("CALL_LINK_MISSING", true)
    val linkError: Boolean get() = missingCallLink || error.contains("INVALID_JOIN_LINK", true)
    /** Ядро отвергло токен ВК: нужен ручной вход (диалог покажется при следующем старте). */
    val vkAuthExpired: Boolean get() = error.contains("AUTH_EXPIRED", true)
    /** Старт заблокирован отсутствием токена ВК (маркер сервиса VK_AUTH_REQUIRED). */
    val vkAuthRequired: Boolean get() = error.contains("VK_AUTH_REQUIRED", true)

    /**
     * Формулировка ошибки ядра для человека. null - известной подстроки нет,
     * наружу идёт сырой текст (он же остаётся в логе без изменений).
     */
    val friendlyError: String? get() = when {
        missingCallLink ->
            "Не указана ссылка на звонок — вставьте её в настройках сервера"
        linkError ->
            "Ссылка на ВК звонок недействительна — вставьте новую сами или запросите её у поддержки"
        error.contains("CALL_FULL", true) ->
            "Звонок переполнен — подключение повторяется автоматически"
        error.contains("FATAL_CAPTCHA_FAILED_NO_STREAMS", true) ->
            "ВК требует проверку, которую не удалось пройти автоматически"
        error.contains("ANON_BLOCKED", true) ->
            "ВК ограничил подключение — попробуйте позже или обратитесь в поддержку"
        vkAuthExpired ->
            "Войдите в ВК заново"
        vkAuthRequired ->
            "Для подключения войдите в ВК"
        else -> null
    }
}
