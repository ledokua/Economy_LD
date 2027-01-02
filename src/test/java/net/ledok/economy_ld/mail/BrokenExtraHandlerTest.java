package net.ledok.economy_ld.mail;

import net.minecraft.SharedConstants;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** A handler built against another version of its mod throws a LinkageError: the mail waits, nothing breaks. */
class BrokenExtraHandlerTest {
    @BeforeAll
    static void register() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        EconomyMail.registerExtra("test:broken", new MailExtraHandler() {
            @Override
            public Component describe(String data) {
                throw new NoSuchMethodError("describe");
            }

            @Override
            public Component canClaim(ServerPlayer player, String data) {
                throw new NoSuchMethodError("canClaim");
            }

            @Override
            public Outcome claim(ServerPlayer player, String data) {
                throw new NoSuchMethodError("claim");
            }

            @Override
            public boolean permanentlyRefused(String data) {
                throw new NoSuchMethodError("permanentlyRefused");
            }
        });
    }

    @Test
    void itsExtrasStayClaimableLater() {
        assertFalse(EconomyMail.permanentlyRefused(new MailExtra("test:broken", "x")));
    }

    @Test
    void itsExtrasAreNamedByTypeAndData() {
        assertEquals("test:broken x", EconomyMail.describe(new MailExtra("test:broken", "x")).getString());
    }
}
