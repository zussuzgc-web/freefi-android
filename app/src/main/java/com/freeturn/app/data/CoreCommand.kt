package com.freeturn.app.data

/** Разбор argv-строки от ядра (`Mobile.configToArgs`) для показа пользователю. */
object CoreCommand {

    // Лог виден на экране и шарится пользователем.
    private val SENSITIVE_FLAGS = setOf("-peer", "-link", "-links", "-obf-key", "-turn", "-client-id", "-sub", "-vk-user-token")

    // Токен ВК - персональный cred даже при выключенном privacy-режиме.
    private val ALWAYS_SENSITIVE_FLAGS = setOf("-vk-user-token")

    private const val MASK = "••••••"

    fun redact(commandLine: String, privacy: Boolean): String {
        if (!privacy) return maskAlways(commandLine)
        // По \s+, а не по одному пробелу: лишний разделитель сдвинул бы пары флаг/значение
        // и в лог, который пользователь шарит, уехал бы хвост секрета.
        val tokens = commandLine.trim().split(Regex("\\s+"))
        return buildString {
            var i = 0
            while (i < tokens.size) {
                val tok = tokens[i]
                if (isNotEmpty()) append(' ')
                append(tok)
                if (tok in SENSITIVE_FLAGS && i + 1 < tokens.size) {
                    append(' ').append(MASK)
                    i += 2
                } else {
                    i++
                }
            }
        }
    }

    /** Маскирует токен ВК всегда; остальное - только по privacy-режиму. */
    private fun maskAlways(commandLine: String): String {
        val tokens = commandLine.trim().split(Regex("\\s+"))
        return buildString {
            var i = 0
            while (i < tokens.size) {
                if (isNotEmpty()) append(' ')
                append(tokens[i])
                if (tokens[i] in ALWAYS_SENSITIVE_FLAGS && i + 1 < tokens.size) {
                    append(' ').append(MASK)
                    i += 2
                } else {
                    i++
                }
            }
        }
    }
}
