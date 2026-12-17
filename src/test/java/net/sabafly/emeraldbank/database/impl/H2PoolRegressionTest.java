package net.sabafly.emeraldbank.database.impl;

import net.sabafly.emeraldbank.bank.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class H2PoolRegressionTest {

    @Test
    void h2UsesHikariPoolSupportsConcurrentQueriesAndClosesCleanly(@TempDir Path tempDir) throws Exception {
        String jdbcUrl = "jdbc:h2:" + tempDir.resolve("data").toAbsolutePath() + ";mode=MySQL";
        H2 h2 = new H2(jdbcUrl);
        h2.setup();

        try {
            // Two simultaneously checked-out connections must be distinct pooled connections
            try (Connection c1 = h2.getConnection(); Connection c2 = h2.getConnection()) {
                assertNotNull(c1);
                assertNotNull(c2);
                assertNotSame(c1, c2);
                assertFalse(c1.isClosed());
                assertFalse(c2.isClosed());
            }

            // Seed 8 users and query concurrently across 8 threads
            List<UUID> uuids = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                UUID id = UUID.randomUUID();
                uuids.add(id);
                h2.saveUser(new User(id, (i + 1) * 100.0, false, null));
            }

            try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
                CountDownLatch startLatch = new CountDownLatch(1);
                List<Future<Integer>> futures = new ArrayList<>();
                for (int t = 0; t < 8; t++) {
                    final int threadIdx = t;
                    futures.add(executor.submit(() -> {
                        startLatch.await();
                        int ok = 0;
                        UUID target = uuids.get(threadIdx);
                        for (int i = 0; i < 50; i++) {
                            assertTrue(h2.existsUser(target));
                            User u = h2.getUser(target);
                            assertEquals((threadIdx + 1) * 100.0, u.wallet());
                            ok++;
                        }
                        return ok;
                    }));
                }
                startLatch.countDown();
                for (Future<Integer> future : futures) {
                    assertEquals(50, future.get(30, TimeUnit.SECONDS));
                }
            }
        } finally {
            h2.close();
            // Idempotent close
            assertDoesNotThrow(h2::close);
        }

        // After close, checking out a connection fails cleanly
        assertThrows(IllegalStateException.class, h2::getConnection);
    }
}
