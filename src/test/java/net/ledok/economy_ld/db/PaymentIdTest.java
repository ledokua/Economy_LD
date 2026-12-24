package net.ledok.economy_ld.db;

import net.ledok.economy_ld.api.MailSendResult;
import net.ledok.economy_ld.api.PaymentKind;
import net.ledok.economy_ld.api.PaymentRecord;
import net.ledok.economy_ld.api.PaymentResult;
import net.ledok.economy_ld.mail.MailContent;
import net.ledok.economy_ld.mail.MailDraft;
import net.ledok.economy_ld.mail.MailKind;
import net.ledok.economy_ld.manager.EconomyManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A give, take or mail with a payment id is applied once, however often it is retried (1.0.16, Duels_LD M-6). */
class PaymentIdTest {
    @TempDir
    Path dir;
    private ExecutorService executor;
    private SqliteEconomyDatabase db;
    private final UUID player = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    @BeforeEach
    void open() {
        executor = Executors.newSingleThreadExecutor();
        db = new SqliteEconomyDatabase(dir.resolve("economy_ld.db"), executor);
        db.initialize().join();
    }

    @AfterEach
    void close() {
        db.shutdown().join();
        executor.shutdownNow();
    }

    @Test
    void aRepeatedGiveIsBookedOnce() {
        String id = "duels:wager:n1:give";
        assertEquals(PaymentResult.APPLIED, db.addBalanceOnce(player, "Mushroom", 300, "DUEL_WIN", "wager n1", id).join());
        assertEquals(PaymentResult.ALREADY_APPLIED, db.addBalanceOnce(player, "Mushroom", 300, "DUEL_WIN", "wager n1", id).join());
        assertEquals(PaymentResult.ALREADY_APPLIED, db.addBalanceOnce(player, "Mushroom", 300, "DUEL_WIN", "wager n1", id).join());

        assertEquals(300L, db.peekBalance(player).join());
        assertEquals(1, db.getTransactionHistory(player, 10).join().size());
        PaymentRecord record = db.findPayment(id).join().orElseThrow();
        assertEquals(PaymentKind.GIVE, record.kind());
        assertEquals(player, record.player());
        assertEquals(300L, record.amount());
        assertEquals(300L, record.applied());
        assertEquals("DUEL_WIN", record.type());
        assertEquals(-1L, record.mailId());
        assertTrue(record.appliedAt() > 0);
    }

    @Test
    void aRepeatedTakeIsBookedOnceAndShortFundsRecordNothing() {
        String id = "duels:wager:n2:take";
        assertEquals(PaymentResult.INSUFFICIENT_FUNDS, db.takeBalanceOnce(player, "Mushroom", 200, "WAGER", "stake", id).join());
        assertTrue(db.findPayment(id).join().isEmpty(), "a refused take leaves the id free");

        db.addBalance(player, "Mushroom", 500).join();
        assertEquals(PaymentResult.APPLIED, db.takeBalanceOnce(player, "Mushroom", 200, "WAGER", "stake", id).join());
        assertEquals(PaymentResult.ALREADY_APPLIED, db.takeBalanceOnce(player, "Mushroom", 200, "WAGER", "stake", id).join());

        assertEquals(300L, db.peekBalance(player).join());
        assertEquals(1, db.getTransactionHistory(player, 10).join().size());
        assertEquals(PaymentKind.TAKE, db.findPayment(id).join().orElseThrow().kind());
    }

    @Test
    void theSameIdForSomethingElseIsAConflict() {
        String id = "duels:wager:n3:give";
        assertEquals(PaymentResult.APPLIED, db.addBalanceOnce(player, "Mushroom", 100, "DUEL_WIN", null, id).join());

        assertEquals(PaymentResult.CONFLICT, db.addBalanceOnce(player, "Mushroom", 101, "DUEL_WIN", null, id).join());
        assertEquals(PaymentResult.CONFLICT, db.addBalanceOnce(other, "Steve", 100, "DUEL_WIN", null, id).join());
        assertEquals(PaymentResult.CONFLICT, db.addBalanceOnce(player, "Mushroom", 100, "REFUND", null, id).join());
        db.addBalance(player, "Mushroom", 1000).join();
        assertEquals(PaymentResult.CONFLICT, db.takeBalanceOnce(player, "Mushroom", 100, "DUEL_WIN", null, id).join());

        assertEquals(1100L, db.peekBalance(player).join());
        assertEquals(0L, db.peekBalance(other).join());
    }

    @Test
    void aGiveClippedByTheCapRecordsWhatMoved() {
        db.addBalance(player, "Mushroom", EconomyDatabase.MAX_BALANCE - 40).join();
        String id = "mod:cap";
        assertEquals(PaymentResult.APPLIED, db.addBalanceOnce(player, "Mushroom", 100, "REWARD", null, id).join());
        PaymentRecord record = db.findPayment(id).join().orElseThrow();
        assertEquals(100L, record.amount());
        assertEquals(40L, record.applied());
    }

    @Test
    void aRepeatedMailIsSentOnce() {
        MailDraft draft = MailDraft.builder(MailKind.REWARD, MailContent.translated("t", "b", List.of()))
                .sender("duels", null).coins(250).to(player).build();
        String id = "duels:wager:n4:mail";

        MailSendResult first = db.sendMailOnce(draft, id).join();
        MailSendResult again = db.sendMailOnce(draft, id).join();

        assertFalse(first.alreadySent());
        assertTrue(first.mailId() > 0);
        assertTrue(again.alreadySent());
        assertEquals(first.mailId(), again.mailId());
        assertEquals(1, db.listMail(player).join().size());
        PaymentRecord record = db.findPayment(id).join().orElseThrow();
        assertEquals(PaymentKind.MAIL, record.kind());
        assertEquals(first.mailId(), record.mailId());
        assertEquals(250L, record.applied());
    }

    @Test
    void aMailThatReachesNobodyRecordsNothing() {
        MailDraft nobody = MailDraft.builder(MailKind.REWARD, MailContent.translated("t", "b", List.of()))
                .sender("duels", null).coins(50).build();
        String id = "duels:wager:n5:mail";

        MailSendResult result = db.sendMailOnce(nobody, id).join();

        assertEquals(-1L, result.mailId());
        assertFalse(result.alreadySent());
        assertTrue(db.findPayment(id).join().isEmpty(), "the id stays free for a retry");
        MailDraft toPlayer = MailDraft.builder(MailKind.REWARD, MailContent.translated("t", "b", List.of()))
                .sender("duels", null).coins(50).to(player).build();
        MailSendResult retry = db.sendMailOnce(toPlayer, id).join();
        assertFalse(retry.alreadySent());
        assertTrue(retry.mailId() > 0);
    }

    @Test
    void aMailCannotReuseAGivesId() {
        String id = "mod:shared";
        db.addBalanceOnce(player, "Mushroom", 10, "REWARD", null, id).join();
        MailDraft draft = MailDraft.builder(MailKind.REWARD, MailContent.translated("t", "b", List.of()))
                .sender("mod", null).to(player).build();

        CompletionException error = assertThrows(CompletionException.class, () -> db.sendMailOnce(draft, id).join());
        assertInstanceOf(IllegalStateException.class, error.getCause());
        assertTrue(db.listMail(player).join().isEmpty());
    }

    @Test
    void idsAreChecked() {
        assertNotNull(EconomyManager.checkPaymentId(null));
        assertNotNull(EconomyManager.checkPaymentId("  "));
        assertNotNull(EconomyManager.checkPaymentId("x".repeat(129)));
        assertNull(EconomyManager.checkPaymentId("x".repeat(128)));
        assertTrue(db.findPayment("never-used").join().isEmpty());
    }
}
