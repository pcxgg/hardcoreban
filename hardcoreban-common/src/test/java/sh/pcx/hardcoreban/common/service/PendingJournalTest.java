package sh.pcx.hardcoreban.common.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanMode;
import sh.pcx.hardcoreban.common.model.BanSource;
import sh.pcx.hardcoreban.common.model.DeathInfo;
import sh.pcx.hardcoreban.common.model.DeathRecord;
import sh.pcx.hardcoreban.common.model.LiftType;
import sh.pcx.hardcoreban.common.model.PlayerStats;

class PendingJournalTest {

    static final UUID ALICE = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    @TempDir
    Path dir;

    @Test
    void everyKindOfWriteRoundTrips() throws IOException {
        DeathInfo where = new DeathInfo("LAVA", "world_nether", 1.5, 64, -2);
        Ban death = new Ban(ALICE, "Alice", 1_000, 2_000, BanSource.DEATH, BanMode.SPECTATOR, 3, "Died", "death",
                where);
        Ban admin = Ban.simple(BOB, "Bob", 1_000, Ban.PERMANENT, BanSource.ADMIN, null, null);
        List<PendingOp> ops = List.of(
                new PendingOp.InsertBan(death),
                new PendingOp.InsertBan(admin),
                new PendingOp.LiftBan(death, LiftType.REVIVED, 1_500, "Bob", null),
                new PendingOp.UpdateExpiry(admin, 9_000),
                new PendingOp.SavePlayer(PlayerStats.empty(ALICE, "Alice")),
                new PendingOp.SavePlayer(new PlayerStats(BOB, "Bob", 2, 5, 3, 6, "VOID", 7, 8, 4, 3, 1, true, true,
                        Boolean.FALSE, Boolean.TRUE)),
                new PendingOp.InsertDeath(new DeathRecord(ALICE, "Alice", 1_000, where, "PLAYER", "Bob", BOB, true,
                        2, false, false, 60_000)),
                new PendingOp.InsertDeath(new DeathRecord(ALICE, "Alice", 2_000, null, "OTHER", null, null, false,
                        -1, true, true, 0)));

        PendingJournal journal = new PendingJournal(dir.resolve("sub/pending.bin"));
        journal.save(ops);
        assertEquals(ops, new PendingJournal(dir.resolve("sub/pending.bin")).load());
    }

    @Test
    void anEmptyQueueRemovesTheFile() throws IOException {
        Path file = dir.resolve("pending.bin");
        PendingJournal journal = new PendingJournal(file);
        assertEquals(List.of(), journal.load());
        journal.save(List.of(new PendingOp.InsertBan(Ban.simple(ALICE, "A", 0, 1, BanSource.DEATH, null, null))));
        assertTrue(Files.exists(file));
        journal.save(List.of());
        assertFalse(Files.exists(file));
    }

    @Test
    void refusesAForeignFile() throws IOException {
        Path file = dir.resolve("pending.bin");
        Files.writeString(file, "not a journal");
        assertThrows(IOException.class, () -> new PendingJournal(file).load());
    }
}
