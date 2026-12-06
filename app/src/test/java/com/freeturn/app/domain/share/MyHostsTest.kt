package com.freeturn.app.domain.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Разбор BuildConfig.MY_HOSTS: от него зависит, откуда тянется список ссылок. */
class MyHostsTest {

    @Test
    fun `parses host port pairs`() {
        assertEquals(
            listOf("77.90.52.175:56257", "94.249.184.241:56001"),
            MyHosts.parseList("77.90.52.175:56257,94.249.184.241:56001")
        )
    }

    @Test
    fun `trims spaces`() {
        assertEquals(
            listOf("77.90.52.175:56257"),
            MyHosts.parseList("  77.90.52.175:56257  ")
        )
    }

    @Test
    fun `keeps hostname`() {
        assertEquals(listOf("my.host.example:8080"), MyHosts.parseList("my.host.example:8080"))
    }

    @Test
    fun `drops junk parts`() {
        assertEquals(
            listOf("77.90.52.175:56257", "94.249.184.241:56001"),
            MyHosts.parseList("77.90.52.175:56257, broken, ,94.249.184.241:56001")
        )
        assertEquals(
            emptyList<String>(),
            MyHosts.parseList("77.90.52.175, :56257, 77.90.52.175:, 1.2.3.4:abc, 1.2.3.4:0, 1.2.3.4:70000")
        )
    }

    @Test
    fun `empty raw stays empty`() {
        assertTrue(MyHosts.parseList("").isEmpty())
        assertTrue(MyHosts.parseList(" , ,").isEmpty())
    }
}
