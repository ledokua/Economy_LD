package net.ledok.economy_ld.db;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Single-player worlds each get their own database; dedicated servers keep theirs where it was (audit L14). */
class DatabaseFactoryTest {
    private final Path game = Path.of("/srv/minecraft").toAbsolutePath();
    private final Path world = Path.of("/home/p/.minecraft/saves/New World/.").toAbsolutePath();

    @Test
    void dedicatedServerKeepsTheGameDirectory() {
        assertEquals(game.resolve("economy_ld.db"), DatabaseFactory.resolve("economy_ld.db", game, false, null));
        assertEquals(game.resolve("data/eco.db"), DatabaseFactory.resolve("data/eco.db", game, false, world));
    }

    @Test
    void singlePlayerUsesTheWorldFolder() {
        assertEquals(Path.of("/home/p/.minecraft/saves/New World/economy_ld.db").toAbsolutePath(),
                DatabaseFactory.resolve("economy_ld.db", game, true, world));
    }

    @Test
    void anAbsolutePathStaysAsItIs() {
        Path absolute = Path.of("/var/lib/eco/economy_ld.db").toAbsolutePath();
        assertEquals(absolute, DatabaseFactory.resolve(absolute.toString(), game, true, world));
        assertEquals(absolute, DatabaseFactory.resolve(absolute.toString(), game, false, null));
    }
}
