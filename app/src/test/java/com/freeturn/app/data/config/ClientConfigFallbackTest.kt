package com.freeturn.app.data.config

import com.freeturn.app.data.server.ServerOpts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class ClientConfigFallbackTest {

    private val anon = ClientConfig(
        serverAddress = "1.2.3.4:56000",
        rtcMethod = RtcMethod.VK_TEAMS_TURN,
        threads = ClientConfig.ANON_MAX_THREADS,
        streamsPerCred = ClientConfig.ANON_MAX_THREADS,
    )

    @Test
    fun fallbackLowersAnonThreadsToSix() {
        assertEquals(ClientConfig.ANON_MAX_THREADS, anon.effectiveAnonThreads())

        val fallback = anon.withAnonFallbackThreads()
        assertEquals(ClientConfig.ANON_FALLBACK_THREADS, fallback.threads)
        assertEquals(ClientConfig.ANON_FALLBACK_THREADS, fallback.streamsPerCred)
        assertEquals(ClientConfig.ANON_FALLBACK_THREADS, fallback.effectiveAnonThreads())
    }

    @Test
    fun fallbackLeavesOtherModesUntouched() {
        val vk = ClientConfig(
            serverAddress = "1.2.3.4:56000",
            rtcMethod = RtcMethod.VK,
            threads = ClientConfig.ANON_MAX_THREADS,
            streamsPerCred = ClientConfig.ANON_MAX_THREADS,
        )
        assertEquals(vk, vk.withAnonFallbackThreads())
        assertEquals(0, vk.effectiveAnonThreads())
    }

    @Test
    fun fallbackJsonCarriesSixStreams() {
        val o = Json.parseToJsonElement(anon.withAnonFallbackThreads().toCoreJson(ServerOpts())).jsonObject
        assertEquals(
            ClientConfig.ANON_FALLBACK_THREADS,
            o["turn"]!!.jsonObject["n"]!!.jsonPrimitive.content.toInt()
        )
        assertEquals(
            ClientConfig.ANON_FALLBACK_THREADS,
            o["vk"]!!.jsonObject["streamsPerCred"]!!.jsonPrimitive.content.toInt()
        )
    }
}
