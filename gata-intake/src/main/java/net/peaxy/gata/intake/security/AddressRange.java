package net.peaxy.gata.intake.security;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A CIDR range such as {@code 10.0.0.0/8} or {@code 2001:db8::/32}, for gata_api_keys.allowed_cidrs.
 *
 * <p>Only address literals are accepted, never host names, so matching never triggers a DNS lookup.
 * IPv4 is parsed here, because {@link InetAddress#getByName} treats text such as {@code 1.2.3.400}
 * as a host name and resolves it. IPv6 is left to {@code getByName} only when the text contains a
 * colon, which it parses as a literal or rejects without a lookup.
 *
 * <p>An IPv4 address never matches an IPv6 range or the reverse. An IPv4-mapped IPv6 address
 * ({@code ::ffff:10.1.2.3}) counts as its IPv4 address, as Java reports it, so a dual-stack listener
 * does not need its ranges written twice.
 */
public record AddressRange(byte[] network, int prefixLength) {

    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");
    private static final Pattern IPV6 = Pattern.compile("[0-9A-Fa-f:.]*:[0-9A-Fa-f:.]*");

    public AddressRange {
        network = network.clone();
        if (prefixLength < 0 || prefixLength > network.length * 8) {
            throw new IllegalArgumentException("Prefix length " + prefixLength + " out of range");
        }
    }

    /** Parses {@code address/prefix}, or a bare address as a single-address range. */
    public static AddressRange parse(String cidr) {
        String text = cidr == null ? "" : cidr.strip();
        int slash = text.indexOf('/');
        String address = slash < 0 ? text : text.substring(0, slash);
        byte[] bytes = literal(address)
                .orElseThrow(() -> new IllegalArgumentException("Not an IP address range: " + cidr))
                .getAddress();
        int prefix;
        try {
            prefix = slash < 0 ? bytes.length * 8 : Integer.parseInt(text.substring(slash + 1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Not an IP address range: " + cidr, e);
        }
        return new AddressRange(bytes, prefix);
    }

    /** Whether the address literal is in the range; false for anything that is not a literal. */
    public boolean contains(String address) {
        Optional<InetAddress> parsed = literal(address);
        if (parsed.isEmpty()) {
            return false;
        }
        byte[] candidate = parsed.get().getAddress();
        if (candidate.length != network.length) {
            return false;
        }
        int fullBytes = prefixLength / 8;
        for (int i = 0; i < fullBytes; i++) {
            if (candidate[i] != network[i]) {
                return false;
            }
        }
        int remainingBits = prefixLength % 8;
        if (remainingBits == 0) {
            return true;
        }
        int mask = (0xFF << (8 - remainingBits)) & 0xFF;
        return (candidate[fullBytes] & mask) == (network[fullBytes] & mask);
    }

    /**
     * The range in the form Postgres {@code cidr} stores: host bits cleared and the prefix always
     * written, so {@code 10.1.2.3/8} becomes {@code 10.0.0.0/8} and {@code 192.0.2.7} becomes
     * {@code 192.0.2.7/32}. The cidr type refuses host bits outright, so ranges are stored in this
     * form rather than as typed.
     */
    public String cidr() {
        byte[] masked = network.clone();
        for (int bit = prefixLength; bit < masked.length * 8; bit++) {
            masked[bit / 8] &= (byte) ~(0x80 >>> (bit % 8));
        }
        try {
            return InetAddress.getByAddress(masked).getHostAddress() + "/" + prefixLength;
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e); // 4 or 16 bytes are always a valid address
        }
    }

    @Override
    public byte[] network() {
        return network.clone();
    }

    private static Optional<InetAddress> literal(String text) {
        if (text == null) {
            return Optional.empty();
        }
        String t = text.strip();
        if (t.startsWith("[") && t.endsWith("]")) {
            t = t.substring(1, t.length() - 1);
        }
        try {
            if (IPV4.matcher(t).matches()) {
                return ipv4(t).map(bytes -> {
                    try {
                        return InetAddress.getByAddress(bytes);
                    } catch (UnknownHostException e) {
                        throw new IllegalStateException(e); // four bytes are always a valid address
                    }
                });
            }
            // A colon makes getByName parse an IPv6 literal or fail; it never resolves such text.
            return IPV6.matcher(t).matches() ? Optional.of(InetAddress.getByName(t)) : Optional.empty();
        } catch (UnknownHostException e) {
            return Optional.empty();
        }
    }

    /** Four decimal parts, each 0 to 255, without leading zeros (which some parsers read as octal). */
    private static Optional<byte[]> ipv4(String text) {
        String[] parts = text.split("\\.");
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.length() > 1 && part.charAt(0) == '0') {
                return Optional.empty();
            }
            int value = Integer.parseInt(part);
            if (value > 255) {
                return Optional.empty();
            }
            bytes[i] = (byte) value;
        }
        return Optional.of(bytes);
    }
}
