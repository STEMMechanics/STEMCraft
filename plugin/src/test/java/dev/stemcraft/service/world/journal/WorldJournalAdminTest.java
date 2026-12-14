package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.command.CommandContext;
import dev.stemcraft.api.config.ConfigFile;
import dev.stemcraft.api.database.DatabaseTransaction;
import dev.stemcraft.api.service.config.ConfigService;
import dev.stemcraft.api.service.database.DatabaseService;
import dev.stemcraft.api.service.event.EventService;
import dev.stemcraft.api.service.task.TaskService;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.sql.DriverManager;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorldJournalAdminTest {
    @Test void recordingSwitchRetainsHistoryAndDisablePurgeRequiresSeparateConfirmation() throws Exception {
        try (var db=DriverManager.getConnection("jdbc:sqlite::memory:"); var bukkit=mockStatic(Bukkit.class)) {
            var world=mock(World.class);
            var id=UUID.randomUUID();
            when(world.getUID()).thenReturn(id);
            when(world.getName()).thenReturn("survival");
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            bukkit.when(() -> Bukkit.getWorld("survival")).thenReturn(world);

            var api=mock(STEMCraftAPI.class);
            var configs=mock(ConfigService.class);
            var config=mock(ConfigFile.class);
            when(api.config()).thenReturn(configs);
            when(configs.load("config.yml")).thenReturn(config);
            when(config.getBoolean(anyString(),anyBoolean())).thenAnswer(call ->
                !call.getArgument(0,String.class).equals("world-journal.external-edits") && call.getArgument(1,Boolean.class));
            var database=mock(DatabaseService.class);
            when(api.database()).thenReturn(database);
            when(database.transaction(any())).thenAnswer(call -> {
                call.<DatabaseTransaction>getArgument(0).execute(db);
                return true;
            });
            when(api.events()).thenReturn(mock(EventService.class));
            when(api.tasks()).thenReturn(mock(TaskService.class));

            var journal=new WorldJournal(api);
            journal.start();
            var store=new JournalStore(api);
            var filter=new JournalStore.Filter(id,null,null,null,null,null,null,null);
            var older=Instant.now().minusSeconds(7200);
            store.appendBatch(List.of(operation(id,older.toEpochMilli()),operation(id,System.currentTimeMillis())));
            var status=command(true,"audit","status","world:survival");
            journal.execute(status);
            verify(status).info("Audit survival: on.");

            var denied=command(false,"audit","disable","world:survival");
            journal.execute(denied);
            verify(denied).error(contains("cannot manage"));
            assertTrue(store.worldOverrides().isEmpty());

            journal.execute(command(true,"audit","disable","world:survival"));
            assertEquals(Boolean.FALSE,store.worldOverrides().get("survival"));
            assertEquals(2,store.find(filter,0,10).size());
            journal.execute(command(true,"audit","enable","world:survival"));
            assertEquals(Boolean.TRUE,store.worldOverrides().get("survival"));

            var cutoff=command(true,"audit","purge","before:1h","world:survival");
            journal.execute(cutoff);
            assertEquals(2,store.find(filter,0,10).size());
            journal.execute(command(true,confirmation(cutoff)));
            assertEquals(1,store.find(filter,0,10).size());
            assertEquals(Boolean.TRUE,store.worldOverrides().get("survival"));

            var preview=command(true,"audit","disable","-d","world:survival");
            journal.execute(preview);
            assertEquals(Boolean.TRUE,store.worldOverrides().get("survival"));
            assertEquals(1,store.find(filter,0,10).size());
            var words=confirmation(preview);
            var bad=words.clone();
            bad[3]="preview:"+UUID.randomUUID();
            journal.execute(command(true,bad));
            assertEquals(1,store.find(filter,0,10).size());
            journal.execute(command(true,words));
            assertEquals(Boolean.FALSE,store.worldOverrides().get("survival"));
            assertTrue(store.find(filter,0,10).isEmpty());
        }
    }

    private static JournalStore.PendingOperation operation(UUID world,long time) {
        return new JournalStore.PendingOperation(world,time,"Tester",UUID.randomUUID(),"SURVIVAL","place",
            List.of(new JournalStore.Change(0,64,0,"minecraft:air","minecraft:stone",null,null,true)));
    }

    private static String[] confirmation(CommandContext preview) {
        var arguments=ArgumentCaptor.forClass(String.class);
        verify(preview,atLeastOnce()).info(arguments.capture());
        return arguments.getAllValues().stream().filter(a -> a.startsWith("Confirm within five minutes: /world "))
            .findFirst().orElseThrow().substring("Confirm within five minutes: /world ".length()).split(" ");
    }

    private static CommandContext command(boolean manage,String... args) {
        var ctx=mock(CommandContext.class);
        when(ctx.isConsole()).thenReturn(true);
        when(ctx.getSenderName()).thenReturn("CONSOLE");
        when(ctx.hasPermission("stemcraft.command.world.audit")).thenReturn(true);
        when(ctx.hasPermission("stemcraft.command.world.audit.manage")).thenReturn(manage);
        when(ctx.numArgs()).thenReturn(args.length);
        when(ctx.getArg(anyInt(),anyString())).thenAnswer(call -> {
            int index=call.getArgument(0);
            return index<args.length ? args[index] : call.getArgument(1);
        });
        return ctx;
    }
}
