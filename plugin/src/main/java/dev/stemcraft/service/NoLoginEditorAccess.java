package dev.stemcraft.service;

import dev.stemcraft.api.service.web.WebServiceRequest;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.URI;
import java.util.Locale;
import java.util.Set;

/** Browser request checks for the explicitly unauthenticated editor. Not used by the console. */
final class NoLoginEditorAccess {
    private static final String PAGE = "/editor";
    private static final Set<String> WRITES = Set.of("POST", "PUT", "PATCH", "DELETE");
    private NoLoginEditorAccess() { }

    static boolean permits(WebServiceRequest request, InetSocketAddress listener, String publicUrl, String version) {
        String host = request.firstHeader("Host");
        if (host == null) return false;
        String origin = expectedOrigin(host, listener, publicUrl);
        if (origin == null) return false;
        String method = request.method().toUpperCase(Locale.ROOT);
        boolean get = "GET".equals(method);
        String suppliedOrigin = request.firstHeader("Origin");
        if ((!get || suppliedOrigin != null) && !origin.equals(suppliedOrigin)) return false;
        String path = request.path();
        if (get && (PAGE.equals(path) || (PAGE + "/").equals(path) || EditorWebServiceImpl.BLOCK_REFERENCE_PATH.equals(path))) return true;
        if (!path.startsWith(PAGE + "/api/") || (PAGE + "/api/events").equals(path)) return false;

        // Private HTTP origins may not provide Fetch Metadata. The custom header
        // still makes cross-origin browser requests preflight. No CORS is enabled.
        String fetchSite = request.firstHeader("Sec-Fetch-Site");
        return (fetchSite == null || "same-origin".equals(fetchSite))
            && version.equals(request.firstHeader("X-STEMCraft-Editor-Version"))
            && (get || WRITES.contains(method));
    }

    private static String expectedOrigin(String host, InetSocketAddress listener, String publicUrl) {
        try {
            URI configured = URI.create(publicUrl);
            String scheme = configured.getScheme();
            if (configured.getHost() != null && configured.getUserInfo() == null
                && ("http".equals(scheme) || "https".equals(scheme))) {
                int port = configured.getPort();
                int defaultPort = "https".equals(scheme) ? 443 : 80;
                String authority = configured.getHost().toLowerCase(Locale.ROOT);
                if (port > 0 && port != defaultPort) authority += ":" + port;
                if (authority.equalsIgnoreCase(host) || (port == defaultPort && (authority + ":" + port).equalsIgnoreCase(host)))
                    return scheme + "://" + authority;
            }
        } catch (IllegalArgumentException ignored) {
            // Malformed config cannot approve an origin; numeric direct access is still available.
        }
        if (listener == null || listener.getAddress() == null) return null;
        InetAddress target = target(host, listener.getPort());
        return target != null && onListener(listener.getAddress(), target) ? "http://" + host : null;
    }

    private static InetAddress target(String host, int expectedPort) {
        if (host == null || host.isBlank()) return null;
        int split = host.startsWith("[") ? host.indexOf(']') + 1 : host.indexOf(':');
        if (split == 0) return null;
        if (split < 0 || split == host.length()) return expectedPort == 80 ? literal(host) : null;
        if (!host.substring(split).equals(":" + expectedPort)) return null;
        return literal(host.substring(0, split));
    }

    private static boolean onListener(InetAddress bound, InetAddress target) {
        if (target.isAnyLocalAddress() || target.isMulticastAddress()) return false;
        if (!bound.isAnyLocalAddress()) return bound.equals(target);
        try {
            return NetworkInterface.getByInetAddress(target) != null;
        } catch (SocketException unavailable) {
            return false;
        }
    }

    private static InetAddress literal(String input) {
        if (input.indexOf('%') >= 0) return null;
        try {
            return InetAddress.ofLiteral(input);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

}
