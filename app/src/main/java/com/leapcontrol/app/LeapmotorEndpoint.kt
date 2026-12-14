package com.leapcontrol.app

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object LeapmotorEndpoint {
    private val domains = listOf("leapmotor.cn", "leapmotor.com")

    fun parse(value: String): HttpUrl? = value.toHttpUrlOrNull()?.takeIf { url ->
        url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
            url.fragment == null && domains.any { domain ->
                url.host == domain || url.host.endsWith(".$domain")
            }
    }
}
