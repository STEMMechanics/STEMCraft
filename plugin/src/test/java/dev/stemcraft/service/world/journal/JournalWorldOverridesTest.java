package dev.stemcraft.service.world.journal;

import dev.stemcraft.api.STEMCraftAPI;
import dev.stemcraft.api.database.DatabaseTransaction;
import dev.stemcraft.api.service.database.DatabaseService;
import java.sql.DriverManager;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JournalWorldOverridesTest {
    @Test void storesExactIndependentValuesAndRetainsThemAcrossStartupAndPrune() throws Exception {
        try (var db=DriverManager.getConnection("jdbc:sqlite::memory:")) {
            var api=mock(STEMCraftAPI.class);
            var database=mock(DatabaseService.class);
            when(api.database()).thenReturn(database);
            when(database.transaction(any())).thenAnswer(call -> {
                db.setAutoCommit(false);
                try {
                    call.<DatabaseTransaction>getArgument(0).execute(db);
                    db.commit();
                    return true;
                } catch (Exception failure) {
                    db.rollback();
                    throw failure;
                } finally { db.setAutoCommit(true); }
            });
            var store=new JournalStore(api);
            store.start();
            assertEquals(Map.of(),store.worldOverrides());
            store.setWorldOverride("survival",false);
            store.setWorldOverride("SURVIVAL",true);
            store.setWorldOverride("creative",true);
            var snapshot=store.worldOverrides();
            assertEquals(Map.of("survival",false,"SURVIVAL",true,"creative",true),snapshot);
            assertThrows(UnsupportedOperationException.class,() -> snapshot.put("other",true));
            store.setWorldOverride("survival",true);
            var restarted=new JournalStore(api);
            restarted.start();
            restarted.prune(Long.MAX_VALUE);
            assertEquals(Map.of("survival",true,"SURVIVAL",true,"creative",true),restarted.worldOverrides());
            assertFalse(snapshot.get("survival"));
            assertThrows(IllegalArgumentException.class,() -> store.setWorldOverride(" ",true));
        }
    }
}
