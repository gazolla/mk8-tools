package tools.mk8.service;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/**
 * Whom a request limit counts. The host (Railway) puts in X-Forwarded-For the address that connected to
 * it, whatever the visitor sent. For a visitor coming through Cloudflare that is Cloudflare's own, shared
 * by many, and the visitor's is in CF-Connecting-IP — believed only from Cloudflare, since the host can
 * also be reached directly.
 */
final class ClientAddress {

    private record Range(byte[] network, int bits) {
        static Range of(String cidr) {
            String[] p = cidr.split("/");
            return new Range(InetAddress.ofLiteral(p[0]).getAddress(), Integer.parseInt(p[1]));
        }

        boolean contains(byte[] address) {
            return address.length == network.length && Arrays.equals(prefix(address, bits), prefix(network, bits));
        }
    }

    private static final List<Range> CLOUDFLARE = load();

    private ClientAddress() {}

    /** The key to count by: {@code forwarded} is X-Forwarded-For, {@code visitor} CF-Connecting-IP, {@code peer} the connection's address. */
    static String of(String forwarded, String visitor, String peer) {
        String edge = forwarded == null || forwarded.isBlank() ? peer : forwarded.split(",")[0].strip();
        InetAddress from = parse(edge);
        if (from == null) return edge;
        InetAddress real = CLOUDFLARE.stream().anyMatch(r -> r.contains(from.getAddress())) ? parse(visitor) : null;
        return key(real != null ? real : from);
    }

    /** An IPv6 visitor owns a whole /64 network: the network is counted, not each address. */
    private static String key(InetAddress a) {
        if (!(a instanceof Inet6Address)) return a.getHostAddress();
        try {
            return InetAddress.getByAddress(prefix(a.getAddress(), 64)).getHostAddress() + "/64";
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] prefix(byte[] address, int bits) {
        byte[] out = new byte[address.length];
        for (int i = 0; i < bits; i++) out[i / 8] |= (byte) (address[i / 8] & (0x80 >> (i % 8)));
        return out;
    }

    /** An address written as one (never a name to look up); null when it is not. */
    private static InetAddress parse(String text) {
        try {
            return text == null ? null : InetAddress.ofLiteral(text.strip());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static List<Range> load() {
        try (InputStream in = ClientAddress.class.getResourceAsStream("/cloudflare-ips.txt")) {
            if (in == null) throw new IllegalStateException("cloudflare-ips.txt is missing from the application");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .map(String::strip).filter(l -> !l.isEmpty() && !l.startsWith("#")).map(Range::of).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
