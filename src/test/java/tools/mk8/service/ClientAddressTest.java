package tools.mk8.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Whom a request limit counts, for every way a request arrives. */
class ClientAddressTest {

    private static final String CLOUDFLARE = "172.68.1.1", VISITOR = "203.0.113.7", DIRECT = "198.51.100.5", PEER = "10.0.0.1";

    @Test
    void throughCloudflareTheVisitorIsCounted() {
        assertEquals(VISITOR, ClientAddress.of(CLOUDFLARE, VISITOR, PEER));
        assertEquals(VISITOR, ClientAddress.of(" " + CLOUDFLARE + " , 10.0.0.9", " " + VISITOR + " ", PEER));
        assertEquals("2001:db8:1:2:0:0:0:0/64", ClientAddress.of("2606:4700::1", "2001:db8:1:2::abcd", PEER));
    }

    @Test
    void comingStraightTheHeaderOfCloudflareIsIgnored() {
        assertEquals(DIRECT, ClientAddress.of(DIRECT, VISITOR, PEER));
        assertEquals(PEER, ClientAddress.of(null, VISITOR, PEER));
        assertEquals(PEER, ClientAddress.of(" ", VISITOR, PEER));
    }

    @Test
    void theEdgesOfARangeAreExact() {
        assertEquals(VISITOR, ClientAddress.of("131.0.72.0", VISITOR, PEER));
        assertEquals(VISITOR, ClientAddress.of("131.0.75.255", VISITOR, PEER));
        assertEquals("131.0.71.255", ClientAddress.of("131.0.71.255", VISITOR, PEER));
        assertEquals("131.0.76.0", ClientAddress.of("131.0.76.0", VISITOR, PEER));
    }

    @Test
    void anInvalidAddressIsNeverUnlimited() {
        assertEquals(CLOUDFLARE, ClientAddress.of(CLOUDFLARE, null, PEER));
        assertEquals(CLOUDFLARE, ClientAddress.of(CLOUDFLARE, "example.com", PEER));
        assertEquals("unknown", ClientAddress.of("unknown", VISITOR, PEER));
    }
}
