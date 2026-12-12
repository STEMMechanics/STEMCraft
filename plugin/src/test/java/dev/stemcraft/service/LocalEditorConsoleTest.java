package dev.stemcraft.service;

import dev.stemcraft.api.service.web.WebServiceRequest;
import dev.stemcraft.service.web.WebPageComponents;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LocalEditorConsoleTest {
    private static final String ORIGIN = "http://127.0.0.1:8950";
    private static final String PATH = "/editor/console/command";

    private WebServiceRequest request(String method, String ip, Map<String,String> values, String command) {
        var headers = new HashMap<String,List<String>>();
        values.forEach((k,v) -> headers.put(k,List.of(v)));
        return new WebServiceRequest(method,PATH,PATH,Map.of(),headers,command.getBytes(StandardCharsets.UTF_8),ip);
    }

    @Test void usesTheSelectedEditorModeWithoutAnExtraKey() {
        assertTrue(LocalEditorConsole.allows("none",false,false));
        assertTrue(LocalEditorConsole.allows("code",true,false));
        assertFalse(LocalEditorConsole.allows("code",false,true));
        assertFalse(LocalEditorConsole.allows("link",true,false));
        assertTrue(LocalEditorConsole.allows("link",false,true));
        assertFalse(LocalEditorConsole.allows("open",true,true));
    }

    @Test void onlyPermitsDirectSameOriginBrowserActions() {
        var headers = new HashMap<>(Map.of("Host","127.0.0.1:8950","Origin",ORIGIN,"Sec-Fetch-Site","same-origin"));
        String loopback = "/127.0.0.1:52000";
        assertFalse(LocalEditorConsole.permitsAction(request("POST",loopback,headers,"list"),ORIGIN));
        headers.put("X-STEMCraft-Console-Request","1");
        assertTrue(LocalEditorConsole.permitsAction(request("POST",loopback,headers,"list"),ORIGIN));
        assertFalse(LocalEditorConsole.permitsAction(request("POST",loopback,headers,"list"),""));
        assertFalse(LocalEditorConsole.permitsAction(request("GET",loopback,headers,"list"),ORIGIN));
        assertFalse(LocalEditorConsole.permitsAction(request("POST","/192.168.1.5:52000",headers,"list"),ORIGIN));
        headers.put("X-Forwarded-For","127.0.0.1");
        assertFalse(LocalEditorConsole.permitsAction(request("POST",loopback,headers,"list"),ORIGIN));
        headers.remove("X-Forwarded-For");
        headers.put("Origin","https://other.invalid");
        assertFalse(LocalEditorConsole.permitsAction(request("POST",loopback,headers,"list"),ORIGIN));
        assertFalse(NoLoginEditorAccess.permits(request("POST",loopback,headers,"list"),
            new java.net.InetSocketAddress("127.0.0.1", 8950), "", "test-version"));
        headers.put("Origin","null");
        var stripped = request("POST",loopback,headers,"list");
        assertTrue(EditorWebServiceImpl.directLocalTransport(stripped,ORIGIN));
        assertFalse(LocalEditorConsole.permitsAction(stripped,ORIGIN));
    }

    @Test void singleCommandOnlyAndOptInLink() {
        assertEquals("list",LocalEditorConsole.command(request("POST","",Map.of()," /list ")));
        assertEquals("",LocalEditorConsole.command(request("POST","",Map.of(),"list\nstop")));
        assertEquals("",LocalEditorConsole.command(request("POST","",Map.of(),"x".repeat(1025))));
        assertFalse(WebPageComponents.editorPage(false,true).contains("Server console"));
        assertTrue(WebPageComponents.editorPage(false,true,true).contains("Server console"));
        assertFalse(WebPageComponents.consolePage().contains("Minecraft commands only"));
    }
}
