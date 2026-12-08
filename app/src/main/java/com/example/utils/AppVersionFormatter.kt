package com.example.utils

import com.example.BuildConfig

object AppVersionFormatter {

    fun normalizeVersion(rawVersion: String = BuildConfig.VERSION_NAME): String {
        val normalized = rawVersion
            .trim()
            .trimStart { ch -> ch == 'v' || ch == 'V' }
            .trim()
        return normalized.ifBlank { "0.0.0" }
    }

    fun formattedAppVersion(rawVersion: String = BuildConfig.VERSION_NAME): String {
        return "v${normalizeVersion(rawVersion)}"
    }

    fun formattedAppVersionLabel(rawVersion: String = BuildConfig.VERSION_NAME): String {
        return "الإصدار: ${formattedAppVersion(rawVersion)}"
    }
}
