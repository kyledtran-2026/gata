package net.peaxy.gata.intake.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AddressRangeTest {

    @Test
    void ipv4Ranges() {
        AddressRange tenSlash8 = AddressRange.parse("10.0.0.0/8");
        assertTrue(tenSlash8.contains("10.1.2.3"));
        assertTrue(tenSlash8.contains("10.255.255.255"));
        assertFalse(tenSlash8.contains("11.0.0.1"));

        AddressRange odd = AddressRange.parse("192.168.4.0/22"); // 192.168.4.0 - 192.168.7.255
        assertTrue(odd.contains("192.168.7.200"));
        assertFalse(odd.contains("192.168.8.1"));
        assertFalse(odd.contains("192.168.3.255"));
    }

    @Test
    void singleAddressesAndEverything() {
        assertTrue(AddressRange.parse("203.0.113.9").contains("203.0.113.9"));
        assertFalse(AddressRange.parse("203.0.113.9/32").contains("203.0.113.10"));
        assertTrue(AddressRange.parse("0.0.0.0/0").contains("198.51.100.1"));
    }

    @Test
    void ipv6Ranges() {
        AddressRange doc = AddressRange.parse("2001:db8::/32");
        assertTrue(doc.contains("2001:db8:1234::1"));
        assertTrue(doc.contains("[2001:db8::abcd]"));
        assertFalse(doc.contains("2001:db9::1"));
    }

    @Test
    void familiesDoNotMix() {
        assertFalse(AddressRange.parse("0.0.0.0/0").contains("2001:db8::1"));
        assertFalse(AddressRange.parse("::/0").contains("10.0.0.1"));
    }

    @Test
    void mappedIpv6CountsAsIpv4() {
        assertTrue(AddressRange.parse("10.0.0.0/8").contains("::ffff:10.1.2.3"));
    }

    @Test
    void neverResolvesNames() {
        AddressRange any = AddressRange.parse("0.0.0.0/0");
        assertFalse(any.contains("localhost"));
        assertFalse(any.contains("example.com"));
        assertFalse(any.contains("1.2.3.400"), "not an address, and not looked up as a name");
        assertFalse(any.contains("010.0.0.1"), "leading zeros are ambiguous");
        assertFalse(any.contains(null));
        assertThrows(IllegalArgumentException.class, () -> AddressRange.parse("intranet.local/24"));
    }

    @Test
    void badRangesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> AddressRange.parse("10.0.0.0/33"));
        assertThrows(IllegalArgumentException.class, () -> AddressRange.parse("10.0.0.0/-1"));
        assertThrows(IllegalArgumentException.class, () -> AddressRange.parse("10.0.0.0/x"));
        assertThrows(IllegalArgumentException.class, () -> AddressRange.parse("2001:db8::/129"));
        assertThrows(IllegalArgumentException.class, () -> AddressRange.parse(""));
    }

    @Test
    void cidrClearsHostBitsAndAlwaysHasAPrefix() {
        assertEquals("10.0.0.0/8", AddressRange.parse("10.1.2.3/8").cidr());
        assertEquals("192.168.4.0/22", AddressRange.parse("192.168.7.200/22").cidr());
        assertEquals("192.0.2.7/32", AddressRange.parse("192.0.2.7").cidr());
        assertEquals("0.0.0.0/0", AddressRange.parse("203.0.113.9/0").cidr());
        assertEquals("2001:db8:0:0:0:0:0:0/32", AddressRange.parse("2001:db8:aa::1/32").cidr());
    }
}
