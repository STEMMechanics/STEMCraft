package dev.stemcraft.service;

import dev.stemcraft.api.service.web.WebServiceRequest;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class NoLoginEditorAccessTest {
    private static final String HOST = "192.168.50.10:8950";
    private static final String ORIGIN = "http://" + HOST;
    private static final String PEER = "/192.168.50.22:51921";
    private static final String VERSION = "editor-test";

    @Test
    void directLanPageAndSameOriginApiWorkWithoutFetchMetadataOnHttp() {
        assertTrue(allowed("GET", "/editor", PEER, Map.of(), listener("192.168.50.10"), ""));
        var version = Map.of("X-STEMCraft-Editor-Version", VERSION);
        assertTrue(allowed("GET", "/editor/api/items/view", PEER, version, listener("192.168.50.10"), ""));
        var write = Map.of("Origin", ORIGIN, "X-STEMCraft-Editor-Version", VERSION);
        assertTrue(allowed("POST", "/editor/api/items/save", PEER, write, listener("192.168.50.10"), ""));
        assertFalse(allowed("POST", "/editor/api/items/save", PEER, version, listener("192.168.50.10"), ""));
        assertFalse(allowed("GET", "/editor/api/items/view", PEER, Map.of(), listener("192.168.50.10"), ""));
        assertFalse(allowed("GET", "/editor/api/items/view", PEER, Map.of("X-STEMCraft-Editor-Version", "old"),
            listener("192.168.50.10"), ""));
    }

    @Test
    void configuredHttpsOpensWithoutTokenFromPublicOrProxiedConnections() {
        String url = "https://dev.stemcraft.example";
        var listener = listener("127.0.0.1");
        var pageHeaders = Map.of("Host", "dev.stemcraft.example", "X-Forwarded-Proto", "https");
        assertTrue(allowed("GET", "/editor", "/203.0.113.5:1234", pageHeaders, listener, url));
        var write = new LinkedHashMap<>(pageHeaders);
        write.put("Origin", url);
        write.put("Sec-Fetch-Site", "same-origin");
        write.put("X-STEMCraft-Editor-Version", VERSION);
        assertTrue(allowed("POST", "/editor/api/items/save", "/127.0.0.1:40000", write, listener, url));
        assertFalse(allowed("POST", "/editor/console/command", PEER, write, listener, url));
        assertFalse(allowed("GET", "/editor/api/events", PEER, write, listener, url));
        write.put("Origin", "https://other.example");
        assertFalse(allowed("POST", "/editor/api/items/save", PEER, write, listener, url));
        write.put("Origin", url);
        write.put("Sec-Fetch-Site", "cross-site");
        assertFalse(allowed("POST", "/editor/api/items/save", PEER, write, listener, url));
        assertFalse(allowed("GET", "/editor", PEER, Map.of("Host", "other.example"), listener, url));
    }

    @Test
    void blockReferenceCanOpenInANewTabWithoutOpeningAnotherNoLoginRoute() {
        var listener = listener("192.168.50.10");
        assertTrue(allowed("GET", "/editor/block-reference", PEER, Map.of(), listener, ""));
        assertFalse(allowed("POST", "/editor/block-reference", PEER, Map.of("Origin", ORIGIN), listener, ""));
        assertFalse(allowed("GET", "/editor/block-reference/extra", PEER, Map.of(), listener, ""));
        assertFalse(allowed("GET", "/editor/block-reference", PEER, Map.of("Host", "wrong.example"), listener, ""));
    }

    @Test
    void acceptsIpv6AndPublicBindWithoutRequiringClientSubnets() {
        assertTrue(allowed("GET", "/editor", "/[2001:db8::42]:52000", Map.of("Host", "[fd12:3456::10]:8950"),
            listener("fd12:3456::10"), ""));
        assertTrue(allowed("GET", "/editor", "/203.0.113.5:1234", Map.of("Host", "203.0.113.10:8950"),
            listener("203.0.113.10"), ""));
        assertFalse(allowed("GET", "/editor", PEER, Map.of("Host", "192.168.50.10:8951"),
            listener("192.168.50.10"), ""));
    }

    @Test
    void wildcardBindingChecksThatTheNumericHostIsAnActualInterface() {
        assertTrue(allowed("GET", "/editor", PEER, Map.of("Host", "127.0.0.1:8950"),
            listener("0.0.0.0"), ""));
        assertFalse(allowed("GET", "/editor", PEER, Map.of("Host", "192.0.2.10:8950"),
            listener("0.0.0.0"), ""));
    }

    private static InetSocketAddress listener(String ip) {
        return new InetSocketAddress(InetAddress.ofLiteral(ip), 8950);
    }

    private static boolean allowed(String method, String path, String remote, Map<String, String> headers,
                                   InetSocketAddress listener, String url) {
        Map<String, List<String>> requestHeaders = new LinkedHashMap<>();
        requestHeaders.put("Host", List.of(HOST));
        headers.forEach((key, value) -> requestHeaders.put(key, List.of(value)));
        return NoLoginEditorAccess.permits(new WebServiceRequest(method, path, path, Map.of(), requestHeaders,
            new byte[0], remote), listener, url, VERSION);
    }
}
