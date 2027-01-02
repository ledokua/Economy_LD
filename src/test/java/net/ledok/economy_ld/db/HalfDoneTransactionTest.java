package net.ledok.economy_ld.db;

import net.ledok.economy_ld.mail.MailAttachment;
import net.ledok.economy_ld.mail.MailContent;
import net.ledok.economy_ld.mail.MailDraft;
import net.ledok.economy_ld.mail.MailKind;
import net.ledok.economy_ld.util.ServerRegistryAccess;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A transaction that ends without commit() leaves nothing behind, whatever was thrown inside it. */
class HalfDoneTransactionTest {
    @TempDir
    Path dir;
    private ExecutorService executor;
    private SqliteEconomyDatabase db;
    private final UUID player = UUID.randomUUID();

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ServerRegistryAccess.set(RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
    }

    @BeforeEach
    void open() {
        executor = Executors.newSingleThreadExecutor();
        db = new SqliteEconomyDatabase(dir.resolve("t.db"), executor);
        db.initialize().join();
        db.addBalance(player, "Player", 100).join();
    }

    @AfterEach
    void close() {
        db.shutdown().join();
        executor.shutdownNow();
    }

    /** The shape of every money method: an Error skips the catch blocks and only the finally block runs. */
    private void spendThenFail() throws SQLException {
        try (Connection conn = db.connection(); Statement st = conn.createStatement()) {
            conn.setAutoCommit(false);
            try {
                st.executeUpdate("UPDATE wallets SET balance = balance - 60");
                throw new NoClassDefFoundError("item component of a broken mod");
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        }
    }

    @Test
    void anErrorInsideATransactionRollsItBack() {
        assertThrows(NoClassDefFoundError.class, this::spendThenFail);
        assertEquals(100L, db.peekBalance(player).join());
    }

    @Test
    void aCommittedTransactionStays() throws SQLException {
        try (Connection conn = db.connection(); Statement st = conn.createStatement()) {
            conn.setAutoCommit(false);
            st.executeUpdate("UPDATE wallets SET balance = balance - 60");
            conn.commit();
            conn.setAutoCommit(true);
        }
        assertEquals(40L, db.peekBalance(player).join());
    }

    @Test
    void aMailWhoseItemCantBeStoredLeavesNoRow() throws SQLException {
        MailAttachment broken = new MailAttachment(new ItemStack(Items.DIAMOND), 1);
        broken.stack().setCount(0); // can't be serialized: thrown after the mail row was inserted
        MailDraft draft = MailDraft.builder(MailKind.ADMIN, MailContent.translated("t", null, java.util.List.of())).sender("s", null)
                .coins(50).item(broken).to(player).build();
        assertThrows(CompletionException.class, () -> db.sendMail(draft).join());
        try (Connection conn = db.connection(); Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM mail")) {
            rs.next();
            assertEquals(0, rs.getInt(1));
        }
    }
}
