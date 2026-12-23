/*
 *
 * Copyright (C) 2026 Tobias Schoene www.yaacc.de
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 3
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */
package de.yaacc.multiroom.discovery;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.net.InetAddress;
import org.junit.Test;

/** Which addresses a discovered server may have: the local network only. */
public class AddressFilterTest {

    private static InetAddress a(String literal) throws Exception {
        return InetAddress.getByName(literal);
    }

    @Test
    public void the_private_ipv4_ranges_are_accepted_with_their_edges() throws Exception {
        for (String ok : new String[]{"10.0.0.0", "10.255.255.255", "172.16.0.1", "172.31.255.255", "192.168.0.1", "192.168.255.255"}) {
            assertTrue(ok, AddressFilter.isAccepted(a(ok)));
            assertTrue(ok, AddressFilter.isAcceptedForDiscovery(a(ok)));
        }
        for (String no : new String[]{"9.255.255.255", "11.0.0.0", "172.15.255.255", "172.32.0.0", "192.167.255.255", "192.169.0.0", "8.8.8.8",
                "100.64.0.1", "100.127.255.255", "1.1.1.1", "203.0.113.9"}) {
            assertFalse(no, AddressFilter.isAccepted(a(no)));
            assertFalse(no, AddressFilter.isAcceptedForDiscovery(a(no)));
        }
    }

    @Test
    public void link_local_is_accepted() throws Exception {
        assertTrue(AddressFilter.isAccepted(a("169.254.1.1")));
        assertTrue(AddressFilter.isAccepted(a("fe80::1")));
        assertTrue(AddressFilter.isAcceptedForDiscovery(a("169.254.1.1")));
        assertTrue(AddressFilter.isAcceptedForDiscovery(a("fe80::1234")));
    }

    @Test
    public void ipv6_unique_local_is_accepted_and_site_local_and_global_are_not() throws Exception {
        assertTrue(AddressFilter.isAccepted(a("fc00::1")));
        assertTrue(AddressFilter.isAccepted(a("fd12:3456::1")));
        assertFalse(AddressFilter.isAccepted(a("fb00::1")));
        assertFalse(AddressFilter.isAccepted(a("fe00::1")));
        assertFalse(AddressFilter.isAccepted(a("fec0::1")));
        assertFalse(AddressFilter.isAccepted(a("2001:db8::1")));
        assertFalse(AddressFilter.isAccepted(a("2606:4700::1111")));
    }

    @Test
    public void loopback_is_local_but_never_a_discovered_address() throws Exception {
        assertTrue(AddressFilter.isAccepted(a("127.0.0.1")));
        assertTrue(AddressFilter.isAccepted(a("::1")));
        assertFalse(AddressFilter.isAcceptedForDiscovery(a("127.0.0.1")));
        assertFalse(AddressFilter.isAcceptedForDiscovery(a("::1")));
    }

    @Test
    public void unspecified_multicast_and_null_are_refused() throws Exception {
        for (String no : new String[]{"0.0.0.0", "::", "224.0.0.251", "239.255.255.250", "ff02::fb"}) {
            assertFalse(no, AddressFilter.isAccepted(a(no)));
            assertFalse(no, AddressFilter.isAcceptedForDiscovery(a(no)));
        }
        assertFalse(AddressFilter.isAccepted(null));
        assertFalse(AddressFilter.isAcceptedForDiscovery(null));
    }
}
