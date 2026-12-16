package com.planyourtv.web

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Tencent scoring key may only be configured from the phone's own browser.
 * These cases pin the fail-closed rule: an address must positively be loopback;
 * a missing or malformed one is treated as remote.
 */
class QuizWebAdminLoopbackTest {
    @Test
    fun loopbackFormsAreRecognised() {
        listOf(
            "127.0.0.1",
            "127.0.0.2",
            "127.255.255.254",
            "::1",
            "0:0:0:0:0:0:0:1",
            "::ffff:127.0.0.1",
            "::ffff:127.1.2.3",
            "localhost",
            "[::1]",
            "::1%lo",
        ).forEach { address ->
            assertTrue("expected loopback: $address", QuizWebAdmin.isLoopbackRemoteAddress(address))
        }
    }

    @Test
    fun remoteAndUnknownAddressesFailClosed() {
        listOf(
            null,
            "",
            "   ",
            "198.51.100.15",
            "10.0.0.2",
            "172.16.1.1",
            "fe80::1",
            "::ffff:198.51.100.15",
            "0:0:0:0:0:0:0:2",
        ).forEach { address ->
            assertFalse("expected remote: $address", QuizWebAdmin.isLoopbackRemoteAddress(address))
        }
    }
}