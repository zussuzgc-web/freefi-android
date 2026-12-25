package com.freeturn.app.data.config

object BypassMode {
    const val VK = RtcMethod.VK
    const val VK_TEAMS = RtcMethod.VK_TEAMS_TURN
    const val VKTEAMS = RtcMethod.VKTEAMS

    const val DEFAULT_VKTEAMS_ROOM = "42ltw9frTtWQ-25jfiOECrsMNWfGfSzpWufoxVbwNLdPBYDHmYTHdR5B"
    const val DEFAULT_VKTEAMS_KEY = "063c7947fdacecaddf8028487c789e3fdcfe4d4c075dae5bb5abe3f3dc3d5ae1"

    val VALUES = listOf(VK, VK_TEAMS, VKTEAMS)

    fun fromMethod(method: String): String = when (method) {
        VK_TEAMS -> VK_TEAMS
        VKTEAMS -> VKTEAMS
        else -> VK
    }
}

fun ClientConfig.withBypassMode(mode: String): ClientConfig = when (BypassMode.fromMethod(mode)) {
    BypassMode.VK_TEAMS -> copy(
        provider = Provider.VK_TEAMS,
        rtcMethod = RtcMethod.VK_TEAMS_TURN,
        threads = ClientConfig.ANON_MAX_THREADS,
        streamsPerCred = ClientConfig.ANON_MAX_THREADS
    )
    BypassMode.VKTEAMS -> copy(
        provider = Provider.VK,
        rtcMethod = RtcMethod.VKTEAMS,
        rtcTransport = "vp8channel",
        rtcRoom = rtcRoom.trim().ifBlank { BypassMode.DEFAULT_VKTEAMS_ROOM },
        rtcKey = rtcKey.trim().takeIf { it.length == 64 } ?: BypassMode.DEFAULT_VKTEAMS_KEY,
        threads = ClientConfig.ANON_MAX_THREADS,
        streamsPerCred = ClientConfig.ANON_MAX_THREADS
    )
    else -> copy(
        provider = Provider.VK,
        rtcMethod = RtcMethod.VK,
        threads = ClientConfig.DEFAULT_THREADS,
        streamsPerCred = ClientConfig.DEFAULT_STREAMS_PER_CRED
    )
}
