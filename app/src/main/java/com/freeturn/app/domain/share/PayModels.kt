package com.freeturn.app.domain.share

/**
 * Модели платёжных ручек statusd (маршруты pay-...). Только данные, без логики:
 * парсинг и транспорт живут в [StatusdClient].
 */

/** Тарифы сервера. enabled=false — платежи выключены, экран показывает «недоступна». */
data class PayPlans(
    val enabled: Boolean,
    val currency: String,
    val plans: List<Plan>,
    /** false - сервер не продаёт новые подписки (только продление). */
    val supportsNew: Boolean = true
) {
    data class Plan(
        val months: Int,
        val amount: Long
    )
}

/** Итог POST /pay/create; null от транспорта — сеть/таймаут (см. StatusdClient). */
sealed interface CreateOrderResult {
    data class Success(
        val orderId: String,
        val payUrl: String,
        val amount: Long,
        val currency: String,
        /** Окно на оплату в секундах; сервер сам гаснет по истечении. */
        val expiresInSec: Long,
        /** Тип заказа: "extend" (продление) или "new" (новая подписка). */
        val type: String = "extend",
        /**
         * cid, за которым сервер закрепил new-заказ. Приходит только для new
         * (для extend null - cid уже известен из ссылки). Без него /pay/status
         * для new отвечает 400.
         */
        val cid: String? = null
    ) : CreateOrderResult

    /** Платежи выключены на сервере. */
    data object Disabled : CreateOrderResult

    /** Клиента нет на этом сервере (cid неизвестен). */
    data object UnknownCid : CreateOrderResult

    /** Прочие ошибки сервера (bad_plan, rate_limited, platega_error, ...). */
    data class Error(val code: String) : CreateOrderResult
}

/** Состояние заказа из GET /pay/status, state — как в контракте сервера. */
data class PayOrderState(
    val state: String,
    val months: Int,
    val amount: Long,
    /** Новый срок подписки в epoch-секундах; 0 = сервер его не вернул. */
    val expires: Long,
    /** Тип заказа: "extend" (продление) или "new" (новая подписка). */
    val type: String = "extend",
    /** freefi:// ссылка новой подписки; только new+applied, иначе null. */
    val link: String? = null
)
