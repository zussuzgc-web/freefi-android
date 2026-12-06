package com.freeturn.app.domain.vkauth

/**
 * OAuth ВК (implicit flow) для токена звонков: ссылка авторизации и разбор
 * redirect-фрагмента `#access_token=...`. Живёт и в ручном диалоге входа
 * (WebView на экране), и в тихом обновлении токена (VkTokenRefresher).
 */
object VkOAuth {

    const val AUTHORIZE_URL =
        "https://oauth.vk.ru/authorize?client_id=6287487&display=mobile" +
            "&redirect_uri=vk6287487%3A%2F%2Fauthorize&scope=offline,video" +
            "&response_type=token&v=5.131"

    private const val BLANK_PREFIX = "https://oauth.vk.ru/blank.html"
    private const val APP_SCHEME = "vk6287487://"

    /** access_token из redirect'а (blank.html или vk6287487://authorize); null - урл не тот. */
    fun parseToken(url: String): String? = param(url, "access_token")?.takeIf { it.isNotBlank() }

    /**
     * user_id из того же redirect-фрагмента (`user_id=12345`); может
     * отсутствовать - null. Годится только числовое значение: vk_id - цифры.
     */
    fun parseUserId(url: String): String? = param(url, "user_id")
        ?.takeIf { it.isNotBlank() && it.all { c -> c.isDigit() } }

    /** Значение параметра фрагмента redirect'а; null - урл не тот / параметра нет. */
    private fun param(url: String, name: String): String? {
        if (!url.startsWith(BLANK_PREFIX) && !url.startsWith(APP_SCHEME)) return null
        val fragment = url.substringAfter('#', "")
        return fragment.split('&')
            .map { it.substringBefore('=') to it.substringAfter('=', "") }
            .firstOrNull { it.first == name }?.second
    }

    /**
     * Экран VK ID: клик по кнопке «Продолжить как <Имя>». Результат:
     * "clicked:<текст>|href:<адрес>|if:<iframe>" - кнопка найдена (и нажата
     * полной последовательностью pointer/mouse событий, если allowClick),
     * "login" - открылся экран входа (тихий провал), "none" - кнопки нет.
     * allowClick=false даёт посмотреть на кнопку, не спамя кликами: невидимая
     * страница может не реагировать на нажатие вовсе.
     */
    fun continueJs(allowClick: Boolean): String = """
        (function(){
          function tap(el){
            var r = el.getBoundingClientRect();
            var opts = {bubbles:true, cancelable:true, view:window,
              clientX:r.left + r.width/2, clientY:r.top + r.height/2};
            if (window.PointerEvent) {
              el.dispatchEvent(new PointerEvent('pointerdown', opts));
              el.dispatchEvent(new MouseEvent('mousedown', opts));
              el.dispatchEvent(new PointerEvent('pointerup', opts));
              el.dispatchEvent(new MouseEvent('mouseup', opts));
            } else {
              el.dispatchEvent(new MouseEvent('mousedown', opts));
              el.dispatchEvent(new MouseEvent('mouseup', opts));
            }
            el.dispatchEvent(new MouseEvent('click', opts));
          }
          var els = document.querySelectorAll('button, a, div[role="button"]');
          for (var i = 0; i < els.length; i++) {
            var t = (els[i].textContent || '').trim();
            if (t.indexOf('Продолжить') === 0) {
              if ($allowClick) { tap(els[i]); }
              return ($allowClick ? 'clicked:' : 'seen:') + t.slice(0, 40) + '|href:' +
                (document.location.href || '').slice(0, 60) +
                '|if:' + document.querySelectorAll('iframe').length;
            }
          }
          if (document.querySelector('input[type="password"]')) return 'login';
          return 'none';
        })()
    """
}
