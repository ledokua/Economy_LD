package net.ledok.economy_ld.db;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The logged give/take write the balance and its transactions row together, on a real SQLite file. */
class LoggedBalanceTest {
    @TempDir
    Path dir;
    private ExecutorService executor;
    private SqliteEconomyDatabase db;
    private final UUID player = UUID.randomUUID();

    @BeforeEach
    void open() {
        executor = Executors.newSingleThreadExecutor();
        db = new SqliteEconomyDatabase(dir.resolve("economy_ld.db"), executor);
        db.initialize().join();
    }

    @AfterEach
    void close() {
        executor.shutdownNow();
    }

    @Test
    void giveLoggedCreditsAndWritesOneRow() {
        db.addBalanceLogged(player, "Mushroom", 1250, "RAID_REWARD", "arenas_ld:void_blossom · nightmare · Lv 40").join();

        assertEquals(1250L, db.getBalance(player, "Mushroom").join());
        List<EconomyDatabase.TransactionEntry> history = db.getTransactionHistory(player, 10).join();
        assertEquals(1, history.size());
        EconomyDatabase.TransactionEntry row = history.get(0);
        assertEquals("RAID_REWARD", row.type());
        assertEquals(1250L, row.amount());
        assertEquals("arenas_ld:void_blossom · nightmare · Lv 40", row.note());
        assertNull(row.fromName(), "a server payout has no sender");
        assertEquals("Mushroom", row.toName());
    }

    @Test
    void takeLoggedDebitsAndWritesOneRow() {
        db.addBalance(player, "Mushroom", 500).join();
        assertTrue(db.takeBalanceLogged(player, "Mushroom", 200, "WAGER", "duel stake").join());

        assertEquals(300L, db.getBalance(player, "Mushroom").join());
        List<EconomyDatabase.TransactionEntry> history = db.getTransactionHistory(player, 10).join();
        assertEquals(1, history.size());
        assertEquals("WAGER", history.get(0).type());
        assertEquals("Mushroom", history.get(0).fromName());
        assertNull(history.get(0).toName());
    }

    @Test
    void takeLoggedWithTooLittleChangesNothing() {
        db.addBalance(player, "Mushroom", 100).join();
        assertFalse(db.takeBalanceLogged(player, "Mushroom", 101, "WAGER", null).join());

        assertEquals(100L, db.getBalance(player, "Mushroom").join());
        assertTrue(db.getTransactionHistory(player, 10).join().isEmpty());
    }

    @Test
    void giveLoggedAtTheCapRecordsWhatWasCredited() {
        db.setBalance(player, "Mushroom", EconomyDatabase.MAX_BALANCE - 300).join();
        db.addBalanceLogged(player, "Mushroom", 1000, "RAID_REWARD", null).join();
        db.addBalanceLogged(player, "Mushroom", 50, "RAID_REWARD", null).join();

        assertEquals(EconomyDatabase.MAX_BALANCE, db.getBalance(player, "Mushroom").join());
        List<EconomyDatabase.TransactionEntry> history = db.getTransactionHistory(player, 10).join();
        assertEquals(List.of(0L, 300L), history.stream().map(EconomyDatabase.TransactionEntry::amount).sorted().toList(),
                "the amount the cap let through (audit L8), not the 1000 and 50 asked for");
    }

    @Test
    void giveWithinCapRefusesInsteadOfClamping() {
        db.setBalance(player, "Mushroom", EconomyDatabase.MAX_BALANCE - 300).join();

        assertFalse(db.addBalanceWithinCap(player, "Mushroom", 301).join());
        assertEquals(EconomyDatabase.MAX_BALANCE - 300, db.getBalance(player, "Mushroom").join());
        assertTrue(db.addBalanceWithinCap(player, "Mushroom", 300).join());
        assertEquals(EconomyDatabase.MAX_BALANCE, db.getBalance(player, "Mushroom").join());
        assertFalse(db.addBalanceWithinCap(player, "Mushroom", 1).join());
        UUID fresh = UUID.randomUUID();
        assertTrue(db.addBalanceWithinCap(fresh, "Newcomer", 25).join());
        assertEquals(25L, db.peekBalance(fresh).join());
    }

    @Test
    void oldGiveStillWritesNoRow() {
        db.addBalance(player, "Mushroom", 70).join();
        assertEquals(70L, db.getBalance(player, "Mushroom").join());
        assertTrue(db.getTransactionHistory(player, 10).join().isEmpty());
    }
}
