package com.fabrimena.wakeywakey.domain

import com.fabrimena.wakeywakey.net.LanEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class WakePlannerTest {

    private val pcLan = listOf(LanEndpoint("192.168.1.20", 24, "192.168.1.255", "AA:BB:CC:DD:EE:FF"))
    private val homeWifi = listOf(ipv4("192.168.1.35") to 24)
    private val otherWifi = listOf(ipv4("10.0.0.8") to 24)
    private val relayHome = WakePlanner.Relay("relay-casa", listOf(LanEndpoint("192.168.1.50", 24, "192.168.1.255", "")))
    private val relayElsewhere = WakePlanner.Relay("relay-otro", listOf(LanEndpoint("172.16.0.9", 16, "172.16.255.255", "")))

    @Test
    fun sameNetwork_sendsDirect_evenWithRelays() {
        assertEquals(WakePlan.Direct, WakePlanner.plan(pcLan, homeWifi, listOf(relayHome)))
    }

    @Test
    fun otherNetwork_usesRelayInThePcNetwork() {
        val plan = WakePlanner.plan(pcLan, otherWifi, listOf(relayElsewhere, relayHome))
        assertEquals(WakePlan.ViaRelays(listOf("relay-casa")), plan)
    }

    @Test
    fun mobileData_usesRelay() {
        assertEquals(WakePlan.ViaRelays(listOf("relay-casa")), WakePlanner.plan(pcLan, emptyList(), listOf(relayHome)))
    }

    @Test
    fun noRelayInThePcNetwork_triesAllRelays() {
        val unknown = WakePlanner.Relay("sin-red", emptyList())
        val plan = WakePlanner.plan(pcLan, emptyList(), listOf(relayElsewhere, unknown))
        assertEquals(WakePlan.ViaRelays(listOf("relay-otro", "sin-red")), plan)
    }

    @Test
    fun otherNetwork_withoutRelay_isUnlikely() {
        assertEquals(WakePlan.DirectUnlikely, WakePlanner.plan(pcLan, otherWifi, emptyList()))
    }

    @Test
    fun mobileData_withoutRelay_isUnavailable() {
        assertEquals(WakePlan.Unavailable, WakePlanner.plan(pcLan, emptyList(), emptyList()))
    }

    @Test
    fun phoneSubnetPrefix_decidesTheMatch() {
        // El celular en 192.168.0.0/16 alcanza a la PC en 192.168.1.20.
        assertEquals(WakePlan.Direct, WakePlanner.plan(pcLan, listOf(ipv4("192.168.7.2") to 16), emptyList()))
        assertEquals(WakePlan.DirectUnlikely, WakePlanner.plan(pcLan, listOf(ipv4("192.168.7.2") to 24), emptyList()))
    }

    @Test
    fun invalidPcPrefix_doesNotMatchEveryRelay() {
        val badPc = listOf(LanEndpoint("192.168.1.20", 0, "255.255.255.255", "AA:BB:CC:DD:EE:FF"))
        val plan = WakePlanner.plan(badPc, emptyList(), listOf(relayElsewhere, relayHome))
        assertEquals(WakePlan.ViaRelays(listOf("relay-otro", "relay-casa")), plan)
    }

    @Test
    fun parseIpv4_acceptsOnlyLiterals() {
        assertEquals(ipv4("10.1.2.3"), WakePlanner.parseIpv4(" 10.1.2.3 "))
        assertNull(WakePlanner.parseIpv4("pc.local"))
        assertNull(WakePlanner.parseIpv4("10.1.2"))
        assertNull(WakePlanner.parseIpv4("10.1.2.256"))
        assertNull(WakePlanner.parseIpv4("10.1.2.-1"))
        assertNull(WakePlanner.parseIpv4("fd7a:115c:a1e0::1"))
    }

    private fun ipv4(text: String) = InetAddress.getByName(text) as Inet4Address
}
