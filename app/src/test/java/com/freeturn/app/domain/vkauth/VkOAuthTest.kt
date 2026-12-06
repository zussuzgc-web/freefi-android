package com.freeturn.app.domain.vkauth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Разбор OAuth redirect ВК: от него зависит сохранение vk_id для «Моих ссылок». */
class VkOAuthTest {

    private val blank = "https://oauth.vk.ru/blank.html#access_token=abc&expires_in=86400&user_id=12345"

    @Test
    fun `user id from blank html fragment`() {
        assertEquals("12345", VkOAuth.parseUserId(blank))
    }

    @Test
    fun `user id from app scheme fragment`() {
        val url = "vk6287487://authorize#access_token=abc&user_id=67890"
        assertEquals("67890", VkOAuth.parseUserId(url))
    }

    @Test
    fun `user id without value or garbage is null`() {
        assertNull(VkOAuth.parseUserId("https://oauth.vk.ru/blank.html#access_token=abc&user_id="))
        assertNull(VkOAuth.parseUserId("https://oauth.vk.ru/blank.html#user_id=abc"))
        assertNull(VkOAuth.parseUserId("https://oauth.vk.ru/blank.html#access_token=abc"))
        assertNull(VkOAuth.parseUserId("https://oauth.vk.ru/blank.html#"))
    }

    @Test
    fun `user id on wrong url is null`() {
        assertNull(VkOAuth.parseUserId("https://example.com/#user_id=12345"))
        assertNull(VkOAuth.parseUserId(""))
    }

    @Test
    fun `token parsing still works after refactor`() {
        assertEquals("abc", VkOAuth.parseToken(blank))
        assertNull(VkOAuth.parseToken("https://oauth.vk.ru/blank.html#user_id=12345"))
    }
}
