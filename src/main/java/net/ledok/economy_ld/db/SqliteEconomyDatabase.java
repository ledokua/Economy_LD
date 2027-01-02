package net.ledok.economy_ld.db;

import net.ledok.economy_ld.EconomyLdMod;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

/**
 * The SQLite database: one connection, opened on first use and kept until {@link #shutdown()}, in WAL mode with
 * {@code synchronous=NORMAL} (audit M2). Every query runs on the single database thread, so the connection is never
 * used by two at once. {@link #connection()} hands out a view of it whose {@code close()} keeps it open: the
 * try-with-resources blocks stay as they are, and a transaction left open by mistake is rolled back there.
 *
 * <p>WAL keeps recent writes in {@code <db>-wal} next to the database until a checkpoint; closing the connection at
 * shutdown folds them back and removes the file. A copy of the database taken while the server runs must include
 * {@code -wal} and {@code -shm}.
 */
public final class SqliteEconomyDatabase extends AbstractJdbcEconomyDatabase {
    private final String jdbcUrl;
    private final Object lock = new Object();
    private @Nullable Connection shared;

    public SqliteEconomyDatabase(Path filePath, ExecutorService executor) {
        super(executor);
        this.jdbcUrl = "jdbc:sqlite:" + filePath.toAbsolutePath();
    }

    @Override
    protected Connection connection() throws SQLException {
        synchronized (lock) {
            if (shared == null || shared.isClosed()) {
                shared = open();
            }
            return borrowed(shared);
        }
    }

    private Connection open() throws SQLException {
        Connection conn = DriverManager.getConnection(jdbcUrl);
        try (Statement statement = conn.createStatement()) {
            // SQLite ignores FOREIGN KEY clauses unless the connection turns them on: without this, a listing could
            // be added to (or outlive) a shop that no longer exists. Rows that are already orphaned are left as they are.
            statement.execute("PRAGMA foreign_keys = ON");
            // Readers don't wait for writers, and a commit no longer syncs the whole file (audit M2).
            try (ResultSet rs = statement.executeQuery("PRAGMA journal_mode = WAL")) {
                String mode = rs.next() ? rs.getString(1) : "?";
                if (!"wal".equalsIgnoreCase(mode)) {
                    EconomyLdMod.LOGGER.warn("Economy database stays in journal mode '{}' (WAL not available here)", mode);
                }
            }
            statement.execute("PRAGMA synchronous = NORMAL");
            statement.execute("PRAGMA busy_timeout = 5000");
        } catch (SQLException e) {
            conn.close();
            throw e;
        }
        return conn;
    }

    /** The shared connection, with a {@code close()} that resets it instead of closing it. */
    private Connection borrowed(Connection real) {
        boolean[] open = {false}; // a transaction was started here and neither committed nor rolled back yet
        return (Connection) Proxy.newProxyInstance(SqliteEconomyDatabase.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.equals("close")) {
                        release(real);
                        return null;
                    }
                    if (name.equals("equals")) {
                        return proxy == args[0];
                    }
                    if (name.equals("hashCode")) {
                        return System.identityHashCode(proxy);
                    }
                    if (name.equals("toString")) {
                        return "SharedConnection[" + jdbcUrl + "]";
                    }
                    try {
                        if (name.equals("setAutoCommit")) {
                            // JDBC commits whatever is open when autocommit comes back on. Every method here does that in
                            // a finally block, which an Error reaches without a rollback: half a payment would be kept.
                            if ((boolean) args[0] && open[0]) {
                                open[0] = false;
                                EconomyLdMod.LOGGER.warn("Economy database: a transaction ended without a commit; rolled back");
                                real.rollback();
                            }
                            method.invoke(real, args);
                            open[0] = !(boolean) args[0];
                            return null;
                        }
                        Object result = method.invoke(real, args);
                        if (name.equals("commit") || (name.equals("rollback") && (args == null || args.length == 0))) {
                            open[0] = false;
                        }
                        return result;
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    /** Back to autocommit, so the next caller doesn't inherit a transaction someone left open. */
    private void release(Connection real) throws SQLException {
        if (real.isClosed() || real.getAutoCommit()) {
            return;
        }
        EconomyLdMod.LOGGER.warn("Economy database: a transaction was left open; rolled back");
        try {
            real.rollback();
        } finally {
            real.setAutoCommit(true);
        }
    }

    @Override
    protected String transactionsSchema() {
        return """
                CREATE TABLE IF NOT EXISTS transactions (
                    id          INTEGER PRIMARY KEY AUTOINCREMENT,
                    type        VARCHAR(16) NOT NULL,
                    from_uuid   VARCHAR(36),
                    to_uuid     VARCHAR(36),
                    amount      BIGINT NOT NULL,
                    note        VARCHAR(255),
                    timestamp   BIGINT NOT NULL
                )
                """;
    }

    @Override
    protected String upsertShopSql() {
        return """
                INSERT INTO shops (id, owner_uuid, is_admin, world, x, y, z, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    owner_uuid = excluded.owner_uuid,
                    is_admin = excluded.is_admin,
                    world = excluded.world,
                    x = excluded.x,
                    y = excluded.y,
                    z = excluded.z
                """;
    }

    /**
     * Closes the connection, which checkpoints the WAL into the database file. EconomyManager calls this after the
     * database thread has finished its queue.
     */
    @Override
    public CompletableFuture<Void> shutdown() {
        synchronized (lock) {
            if (shared != null) {
                try {
                    shared.close();
                } catch (SQLException e) {
                    return CompletableFuture.failedFuture(e);
                } finally {
                    shared = null;
                }
            }
        }
        return CompletableFuture.completedFuture(null);
    }
}
