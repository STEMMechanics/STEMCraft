package dev.stemcraft.feature;

import org.bukkit.Location;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

/** Typed, bounded ScriptBlocks profile for server-side custom item use. */
final class ItemScriptProgram {
    enum MessageType { INFO, SUCCESS, WARNING, ERROR }

    interface Context {
        Location respawnPoint();
        boolean teleport(Location location);
        void tell(MessageType type, String message);
    }

    @FunctionalInterface private interface Statement {
        void run(Context ctx);
    }

    private final List<Statement> statements;

    private ItemScriptProgram(List<Statement> statements) {
        this.statements = statements;
    }

    static ItemScriptProgram compile(Object source, String path) {
        if (!(source instanceof List<?> events) || events.size() != 1) {
            throw invalid(path, "expected one item-use event");
        }
        Map<?, ?> event = map(events.getFirst(), path + "[0]");
        keys(event, path + "[0]", Set.of("event", "do"));
        if (!"item-use".equals(event.get("event"))) {
            throw invalid(path + "[0].event", "expected item-use");
        }
        return new ItemScriptProgram(blocks(event.get("do"), path + "[0].do", 0, new int[1]));
    }

    void run(Context ctx) {
        run(statements, ctx);
    }

    private static void run(List<Statement> branch, Context ctx) {
        for (Statement statement : branch) statement.run(ctx);
    }

    private static List<Statement> blocks(Object raw, String path, int depth, int[] count) {
        if (!(raw instanceof List<?> list)) throw invalid(path, "expected a list of blocks");
        if (depth > 16 || list.size() > 128) throw invalid(path, "script is too large");
        return IntStream.range(0, list.size()).mapToObj(i -> {
            String at = path + "[" + i + "]";
            if (++count[0] > 128) throw invalid(at, "script has more than 128 blocks");
            Map<?, ?> block = map(list.get(i), at);
            Statement statement = compileBlock(block, at, depth, count);
            return (Statement) ctx -> {
                try {
                    statement.run(ctx);
                } catch (ScriptFailure failure) {
                    throw failure;
                } catch (RuntimeException failure) {
                    throw new ScriptFailure(at, failure);
                }
            };
        }).toList();
    }

    private static Statement compileBlock(Map<?, ?> block, String at, int depth, int[] count) {
        if (block.containsKey("if")) {
            keys(block, at, Set.of("if", "then", "else"));
            Map<?, ?> condition = map(block.get("if"), at + ".if");
            keys(condition, at + ".if", Set.of("has-respawn-point"));
            checkedPlayerMap(condition.get("has-respawn-point"), at + ".if.has-respawn-point");
            var yes = blocks(block.get("then"), at + ".then", depth + 1, count);
            var no = block.containsKey("else") ? blocks(block.get("else"), at + ".else", depth + 1, count)
                : List.<Statement>of();
            return ctx -> run(ctx.respawnPoint() != null ? yes : no, ctx);
        }
        if (block.containsKey("teleport")) {
            keys(block, at, Set.of("teleport"));
            Map<?, ?> args = map(block.get("teleport"), at + ".teleport");
            keys(args, at + ".teleport", Set.of("player", "to"));
            player(args.get("player"), at + ".teleport.player");
            Map<?, ?> to = map(args.get("to"), at + ".teleport.to");
            keys(to, at + ".teleport.to", Set.of("respawn-point"));
            checkedPlayerMap(to.get("respawn-point"), at + ".teleport.to.respawn-point");
            return ctx -> {
                Location target = ctx.respawnPoint();
                if (target == null || !ctx.teleport(target)) {
                    throw new ScriptFailure(at, null);
                }
            };
        }
        if (block.containsKey("tell")) {
            keys(block, at, Set.of("tell"));
            Map<?, ?> args = map(block.get("tell"), at + ".tell");
            keys(args, at + ".tell", Set.of("player", "type", "message"));
            player(args.get("player"), at + ".tell.player");
            Object rawType = args.containsKey("type") ? args.get("type") : "info";
            MessageType type;
            try {
                type = MessageType.valueOf(string(rawType, at + ".tell.type").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException exception) {
                throw invalid(at + ".tell.type", "expected info, success, warning or error; got " + rawType);
            }
            String text = string(args.get("message"), at + ".tell.message");
            return ctx -> ctx.tell(type, text);
        }
        throw invalid(at, "unknown block; expected if, teleport or tell");
    }

    private static void checkedPlayerMap(Object value, String path) {
        Map<?, ?> args = map(value, path);
        keys(args, path, Set.of("player"));
        player(args.get("player"), path + ".player");
    }

    private static void player(Object value, String path) {
        if (!"event.player".equals(value)) throw invalid(path, "expected the item-use player chip (event.player)");
    }

    private static String string(Object value, String path) {
        if (!(value instanceof String text) || text.isBlank() || text.length() > 512) {
            throw invalid(path, "expected non-empty text up to 512 characters");
        }
        return text;
    }

    private static Map<?, ?> map(Object value, String path) {
        if (!(value instanceof Map<?, ?> map)) throw invalid(path, "expected named block inputs");
        return map;
    }

    private static void keys(Map<?, ?> object, String path, Set<String> known) {
        for (Object key : object.keySet()) {
            if (!(key instanceof String name) || !known.contains(name)) {
                throw invalid(path, "unknown field " + key);
            }
        }
    }

    private static IllegalArgumentException invalid(String path, String reason) {
        return new IllegalArgumentException(path + ": " + reason);
    }

    static final class ScriptFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;
        ScriptFailure(String block, Throwable cause) { super(block, cause); }
    }
}
