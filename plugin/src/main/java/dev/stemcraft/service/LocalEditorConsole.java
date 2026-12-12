package dev.stemcraft.service;

import dev.stemcraft.api.service.web.WebServiceRequest;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Local-only transport and access policy for the editor console. */
final class LocalEditorConsole {
    static final String PATH = "/editor/console";
    static final String PERMISSION = "stemcraft.editor.console";
    private static final int LOG_BYTES = 64 * 1024;

    private LocalEditorConsole() {}

    static boolean allows(String mode, boolean localCodeSession, boolean permittedPlayer) {
        return switch (mode) {
            case "none" -> true;
            case "code" -> localCodeSession;
            case "link" -> permittedPlayer;
            default -> false;
        };
    }

    static boolean permitsAction(WebServiceRequest req, String origin) {
        return "POST".equals(req.method()) && "same-origin".equals(req.firstHeader("Sec-Fetch-Site"))
            && "1".equals(req.firstHeader("X-STEMCraft-Console-Request"))
            && EditorWebServiceImpl.permitsLocalRequest(req, origin);
    }

    static String command(WebServiceRequest request) {
        if (request.body().length > 1024) return "";
        String raw = request.bodyAsString();
        if (raw.codePoints().anyMatch(Character::isISOControl)) return "";
        String line = raw.strip();
        if (line.startsWith("/")) line = line.substring(1);
        return line.strip().isEmpty() ? "" : line;
    }

    static String tail(Path log) throws IOException {
        try (var file = Files.newByteChannel(log, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long length = file.size();
            long offset = Math.max(0, length - LOG_BYTES);
            ByteBuffer buffer = ByteBuffer.allocate((int)(length - offset));
            file.position(offset);
            while (buffer.hasRemaining() && file.read(buffer) > 0) { /* bounded snapshot */ }
            String text = new String(buffer.array(), 0, buffer.position(), StandardCharsets.UTF_8);
            int firstNewline = text.indexOf('\n');
            return offset > 0 && firstNewline >= 0 ? text.substring(firstNewline + 1) : text;
        }
    }
}
