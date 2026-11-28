package net.ledok.economy_ld.mail;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class MailClaimPlanTest {

    /** Live extras: "ok:…" can be taken, "busy:…" not right now; "dead:…" never can. */
    private static String refusal(List<MailExtra> extras, boolean itemsOrCoins) {
        return MailClaimPlan.claimRefusal(extras, itemsOrCoins, extra -> extra.data().startsWith("dead"),
                extra -> extra.data().startsWith("ok") ? null : "no " + extra.data(), "fallback");
    }

    private static MailExtra extra(String data) {
        return new MailExtra("eden_ld:wardrobe", data);
    }

    @Test
    void noExtrasOrAllClaimable() {
        assertNull(refusal(List.of(), true));
        assertNull(refusal(List.of(extra("ok:a"), extra("ok:b")), false));
    }

    @Test
    void oneLiveRefusalBlocksTheWholeMail() {
        assertEquals("no busy:b", refusal(List.of(extra("ok:a"), extra("busy:b")), true));
    }

    @Test
    void deadExtrasDontHoldUpTheRest() {
        assertNull(refusal(List.of(extra("dead:a"), extra("ok:b")), false));
        assertNull(refusal(List.of(extra("dead:a")), true));
        assertEquals("no busy:b", refusal(List.of(extra("dead:a"), extra("busy:b")), true));
    }

    @Test
    void onlyDeadExtrasAnswerTheirReason() {
        assertEquals("no dead:a", refusal(List.of(extra("dead:a"), extra("dead:b")), false));
        assertEquals("fallback", MailClaimPlan.claimRefusal(List.of(extra("dead:a")), false, e -> true, e -> null,
                "fallback"));
    }

    /** A test mail: its name, whether its extras refuse, how many slots its items need. */
    private record M(String name, boolean refused, int slots) {
    }

    @Test
    void claimAllSkipsBlockedAndFullMails() {
        // Room for 3 slots: a (2) fits, b is blocked, c (2) doesn't fit beside a, d (1) does.
        List<M> mails = List.of(new M("a", false, 2), new M("b", true, 0), new M("c", false, 2), new M("d", false, 1));
        MailClaimPlan.All<M, String> plan = MailClaimPlan.all(mails, m -> m.refused() ? "no " + m.name() : null,
                taken -> taken.stream().mapToInt(M::slots).sum() <= 3);
        assertEquals(List.of("a", "d"), plan.taken().stream().map(M::name).toList());
        assertEquals(1, plan.noSpace());
        assertEquals(1, plan.blocked());
        assertEquals("no b", plan.firstRefusal());
    }

    @Test
    void claimAllWithEverythingBlocked() {
        MailClaimPlan.All<M, String> plan = MailClaimPlan.all(List.of(new M("x", true, 0), new M("y", true, 0)),
                m -> m.refused() ? "no " + m.name() : null, taken -> true);
        assertEquals(List.of(), plan.taken());
        assertEquals(2, plan.blocked());
        assertEquals("no x", plan.firstRefusal());
    }
}
