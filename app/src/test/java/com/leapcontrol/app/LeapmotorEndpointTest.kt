package com.leapcontrol.app

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LeapmotorEndpointTest {
    @Test fun acceptsOfficialHttpsEndpoints() {
        assertNotNull(LeapmotorEndpoint.parse("https://appuser.leapmotor.cn/path?query=1"))
        assertNotNull(LeapmotorEndpoint.parse("https://appgateway.leapmotor.com/path"))
    }

    @Test fun rejectsInsecureOrUnexpectedEndpoints() {
        listOf(
            "http://appgateway.leapmotor.com/path",
            "https://appgateway.leapmotor.com:8443/path",
            "https://leapmotor.com.example.org/path",
            "https://notleapmotor.com/path",
            "https://user@appgateway.leapmotor.com/path",
            "https://appgateway.leapmotor.com/path#fragment",
        ).forEach { url -> assertNull(url, LeapmotorEndpoint.parse(url)) }
    }
}
