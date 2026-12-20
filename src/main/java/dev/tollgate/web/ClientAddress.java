package dev.tollgate.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * Who the current request comes from, for limits per person. Behind a proxy this is the visitor's own
 * address only when "server.forward-headers-strategy" is on, which docker-compose.online.yml does.
 */
@Component
public class ClientAddress {

    private static final int NETWORK_BYTES = 8;

    private final HttpServletRequest request;

    /** @param request a stand-in from Spring that always means the request being handled now */
    ClientAddress(HttpServletRequest request) {
        this.request = request;
    }

    public String current() {
        return group(request.getRemoteAddr());
    }

    /**
     * An IPv6 address is shortened to its /64 network. One person usually has that whole network, so
     * counting single addresses would give them as many tries as they like.
     */
    static String group(String address) {
        try {
            InetAddress parsed = InetAddress.ofLiteral(address);
            return parsed instanceof Inet6Address
                    ? HexFormat.of().formatHex(Arrays.copyOf(parsed.getAddress(), NETWORK_BYTES)) + "/64"
                    // Java's own spelling, so ::ffff:203.0.113.7 and 203.0.113.7 share one counter.
                    : parsed.getHostAddress();
        } catch (IllegalArgumentException e) {
            // Not an address we can read. Use it as it is: still one counter for one caller.
            return address;
        }
    }
}
