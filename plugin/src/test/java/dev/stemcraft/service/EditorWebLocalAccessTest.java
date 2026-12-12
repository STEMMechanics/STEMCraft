package dev.stemcraft.service;

import dev.stemcraft.api.service.web.WebServiceRequest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EditorWebLocalAccessTest {
    private static final String ORIGIN = "http://127.0.0.1:8950";
    private static final String HOST = "127.0.0.1:8950";

    @Test
    void permitsDirectLocalPageAndSameOriginWrites() {
        assertTrue(allowed("GET", "/127.0.0.1:51000", Map.of("Host", List.of(HOST)), ORIGIN));
        assertTrue(allowed("POST", "/127.0.0.1:51000",
            Map.of("host", List.of(HOST), "origin", List.of(ORIGIN)), ORIGIN));
    }

    @Test
    void deniesNonLocalInactiveProxiedAndCrossOriginRequests() {
        assertFalse(allowed("GET", "/192.168.0.22:51000", Map.of("Host", List.of(HOST)), ORIGIN));
        assertFalse(allowed("GET", "/127.0.0.1:51000", Map.of("Host", List.of(HOST)), ""));
        assertFalse(allowed("GET", "/127.0.0.1:51000", Map.of("Host", List.of("example.test:8950")), ORIGIN));
        assertFalse(allowed("GET", "/127.0.0.1:51000",
            Map.of("Host", List.of(HOST), "X-Forwarded-Host", List.of(HOST)), ORIGIN));
        assertFalse(allowed("PUT", "/127.0.0.1:51000", Map.of("Host", List.of(HOST)), ORIGIN));
        assertFalse(allowed("POST", "/127.0.0.1:51000",
            Map.of("Host", List.of(HOST), "Origin", List.of("http://example.test")), ORIGIN));
    }

    @Test
    void noAuthAllowsAllEditorModulesOnlyThroughSameOriginBrowserRequests() {
        var sameOrigin = Map.of("Sec-Fetch-Site", List.of("same-origin"),
            "X-STEMCraft-Editor-Version", List.of("test-version"));
        assertTrue(noAuth("GET", "/editor", Map.of()));
        assertTrue(noAuth("GET", "/editor/api/items/view", sameOrigin));
        assertTrue(noAuth("GET", "/editor/api/settings/view", sameOrigin));
        assertTrue(noAuth("GET", "/editor/api/players/view", sameOrigin));
        assertTrue(noAuth("POST", "/editor/api/players/scripts/save", sameOrigin));
        assertFalse(noAuth("GET", "/editor/api/players/view", Map.of()));
        assertFalse(noAuth("POST", "/editor/api/players/scripts/save", Map.of(
            "Sec-Fetch-Site", List.of("cross-site"), "X-STEMCraft-Editor-Version", List.of("test-version"))));
        assertTrue(noAuth("GET", "/editor/api/revision", sameOrigin));
        assertFalse(noAuth("GET", "/editor/api/revision", Map.of()));
        assertFalse(noAuth("GET", "/editor/api/events", sameOrigin));
        assertTrue(noAuth("POST", "/editor/api/items/save", sameOrigin));
        assertTrue(noAuth("POST", "/editor/api/packs/save", sameOrigin));
        assertFalse(noAuth("GET", "/editor/api/items/view", Map.of()));
        assertFalse(noAuth("POST", "/editor/api/items/save", Map.of("Sec-Fetch-Site", List.of("cross-site"))));
        assertFalse(noAuth("POST", "/editor/local-login", sameOrigin));
    }

    @Test
    void noAuthEditorDoesNotShowAnAuthenticationBanner() {
        var page = dev.stemcraft.service.web.WebPageComponents.editorPage(false, true);
        assertFalse(page.contains("notice show"));
        assertFalse(page.contains("without sign-in"));
        assertFalse(page.contains("data-editor-preview"));
        assertTrue(dev.stemcraft.service.web.WebPageComponents.editorPage(true, false).contains("data-editor-preview"));
    }

    @Test
    void editorNoticesUseAnAccessibleToastRegionOutsideTheWorkspace() {
        var page = dev.stemcraft.service.web.WebPageComponents.editorPage(false, true);
        assertFalse(page.contains("id=\"notice\""));
        assertTrue(page.contains("id=\"editorToasts\" class=\"editor-toasts\" role=\"region\""));
        assertTrue(page.contains("id=\"editorToastStatus\" class=\"editor-toast-live\" role=\"status\""));
        assertTrue(page.contains("id=\"editorToastAlert\" class=\"editor-toast-live\" role=\"alert\""));
        assertTrue(page.indexOf("</main>") < page.indexOf("id=\"editorToasts\""));
    }

    @Test
    void mismatchedBrowserCodeCannotReadOrWriteEditorData() {
        var path = "/editor/api/items/view";
        var version = dev.stemcraft.service.web.WebPageComponents.editorVersion();
        assertFalse(version.isBlank());
        assertTrue(dev.stemcraft.service.web.WebPageComponents.editorPage().contains("/assets/editor.js?v=" + version));
        assertFalse(EditorWebServiceImpl.matchesEditorVersion(new WebServiceRequest("GET",
            path, path, Map.of(), Map.of("Sec-Fetch-Site", List.of("same-origin")), new byte[0], "")));
        assertFalse(EditorWebServiceImpl.matchesEditorVersion(new WebServiceRequest("POST",
            path, path, Map.of(), Map.of("X-STEMCraft-Editor-Version", List.of("old-code")), new byte[0], "")));
        assertTrue(EditorWebServiceImpl.matchesEditorVersion(new WebServiceRequest("GET",
            path, path, Map.of(), Map.of("X-STEMCraft-Editor-Version", List.of(version)), new byte[0], "")));
    }

    private static boolean noAuth(String method, String path, Map<String, List<String>> headers) {
        var browser = new java.util.LinkedHashMap<>(headers);
        browser.put("Host", List.of(HOST));
        if (!"GET".equals(method)) browser.put("Origin", List.of(ORIGIN));
        return NoLoginEditorAccess.permits(
            new WebServiceRequest(method, path, path, Map.of(), browser, new byte[0], "/127.0.0.1:51000"),
            new java.net.InetSocketAddress("127.0.0.1", 8950), "", "test-version");
    }

    private static boolean allowed(String method, String remote, Map<String, List<String>> headers, String origin) {
        return EditorWebServiceImpl.permitsLocalRequest(
            new WebServiceRequest(method, "/editor", "/editor", Map.of(), headers, new byte[0], remote), origin);
    }
}
