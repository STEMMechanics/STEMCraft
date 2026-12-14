package dev.stemcraft.service.world.trim;

import dev.stemcraft.api.command.CommandContext;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** The trim action is positional; an optional world selector can appear anywhere after trim. */
record WorldTrimArguments(String action,String world,List<String> operands) {
    private static final int MAX_COORDINATE=1_875_000;
    record Chunk(int x,int z) {}

    static WorldTrimArguments parse(CommandContext ctx) {
        String world=null;
        var words=new ArrayList<String>();
        for (int i=1;i<ctx.numArgs();i++) {
            String word=ctx.getArg(i,"");
            if (word.regionMatches(true,0,"world:",0,6)) {
                if (world!=null) throw new IllegalArgumentException("Specify world: only once.");
                world=word.substring(6);
            } else words.add(word);
        }
        String action=words.isEmpty() ? "" : words.removeFirst().toLowerCase(Locale.ROOT);
        return new WorldTrimArguments(action,world,List.copyOf(words));
    }

    String resolveWorld(CommandContext ctx) {
        String selected=world;
        if (selected==null && ctx.getSender() instanceof Player player) selected=player.getWorld().getName();
        if (selected==null || !selected.matches("[A-Za-z0-9_-]{1,64}"))
            throw new IllegalArgumentException("Specify a world, for example world:survival.");
        return selected;
    }

    Chunk protectedChunk(CommandContext ctx,String selected) {
        if (operands.size()==2) return new Chunk(coordinate(operands.get(0)),coordinate(operands.get(1)));
        if (!operands.isEmpty()) throw new IllegalArgumentException("Give both chunk coordinates: X Z.");
        if (!(ctx.getSender() instanceof Player player) || !selected.equals(player.getWorld().getName()))
            throw new IllegalArgumentException("Give chunk X Z when targeting another world or using the console.");
        var location=player.getLocation();
        return new Chunk(location.getBlockX()>>4,location.getBlockZ()>>4);
    }

    /** A chat button may only confirm the specific preview whose ID it carries. */
    String confirmation() {
        if (operands.isEmpty()) return null;
        if (operands.size()==1 && operands.getFirst().startsWith("preview:")) {
            String token=operands.getFirst().substring(8);
            try {
                UUID id=UUID.fromString(token);
                if (id.toString().equals(token)) return token;
            } catch (IllegalArgumentException ignored) { }
        }
        throw new IllegalArgumentException("Use /world trim confirm [world:<name>].");
    }

    private static int coordinate(String text) {
        try {
            int value=Integer.parseInt(text);
            if (value>=-MAX_COORDINATE && value<=MAX_COORDINATE) return value;
        } catch (NumberFormatException ignored) { }
        throw new IllegalArgumentException("Use whole chunk coordinates, not block coordinates.");
    }
}
