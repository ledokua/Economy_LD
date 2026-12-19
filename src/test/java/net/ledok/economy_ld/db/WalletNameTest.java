package net.ledok.economy_ld.db;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A name belongs to one wallet; name lookups ignore case and use an index (audit L6). */
class WalletNameTest {
    @TempDir
    Path dir;
    private Path file;
    private ExecutorService executor;
    private SqliteEconomyDatabase db;
    private final UUID oldOwner = UUID.randomUUID();
    private final UUID newOwner = UUID.randomUUID();

    @BeforeEach
    void open() {
        file = dir.resolve("economy_ld.db");
        executor = Executors.newSingleThreadExecutor();
        db = new SqliteEconomyDatabase(file, executor);
        db.initialize().join();
    }

    @AfterEach
    void close() {
        executor.shutdownNow();
    }

    @Test
    void aTakenNameLeavesTheOldWallet() {
        db.addBalance(oldOwner, "Steve", 100).join();
        // Steve renamed; someone else now plays as "steve".
        db.addBalance(newOwner, "steve", 7).join();

        assertEquals(Optional.of(newOwner), db.getUuidByUsername("STEVE").join());
        assertEquals(OptionalLong.of(7L), db.getBalanceByUsername("Steve").join());
        String placeholder = db.getUsernameByUuid(oldOwner).join().orElseThrow();
        assertEquals(oldOwner.toString().substring(0, 16), placeholder);
        assertFalse(db.getAllUsernames().join().contains("Steve"));
        assertEquals(100L, db.peekBalance(oldOwner).join(), "only the name moves, never the coins");

        // The old owner logs in under a new name.
        db.getBalance(oldOwner, "Alex").join();
        assertEquals(Optional.of(oldOwner), db.getUuidByUsername("alex").join());
        assertEquals(Optional.of(newOwner), db.getUuidByUsername("steve").join());
    }

    @Test
    void anOldDuplicateIsResolvedWhenTheHolderIsSeenAgain() throws SQLException {
        db.addBalance(oldOwner, "Steve", 100).join();
        db.addBalance(newOwner, "Alex", 7).join();
        // Two wallets sharing a name, as databases from before the fix may hold.
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
             PreparedStatement ps = conn.prepareStatement("UPDATE wallets SET username = 'Steve' WHERE uuid = ?")) {
            ps.setString(1, newOwner.toString());
            ps.executeUpdate();
        }
        // The lookup is deterministic: the most recently created wallet.
        assertEquals(Optional.of(newOwner), db.getUuidByUsername("steve").join());

        // A read by the current holder (unchanged name) clears the stale copy.
        db.getBalance(newOwner, "Steve").join();
        assertEquals(oldOwner.toString().substring(0, 16), db.getUsernameByUuid(oldOwner).join().orElseThrow());
        assertEquals(Optional.of(newOwner), db.getUuidByUsername("Steve").join());
    }

    @Test
    void nameLookupsUseTheIndex() throws SQLException {
        List<String> plan = new ArrayList<>();
        try (Connection conn = db.connection();
             PreparedStatement ps = conn.prepareStatement(
                     "EXPLAIN QUERY PLAN SELECT uuid FROM wallets WHERE username = ? COLLATE NOCASE ORDER BY rowid DESC LIMIT 1")) {
            ps.setString(1, "Steve");
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    plan.add(rs.getString("detail"));
                }
            }
        }
        assertTrue(plan.stream().anyMatch(line -> line.contains("USING INDEX wallets_username")), plan.toString());
        assertTrue(plan.stream().noneMatch(line -> line.contains("TEMP B-TREE")), plan.toString());
    }
}
