package sh.pcx.hardcoreban.common.service;

import java.util.UUID;
import sh.pcx.hardcoreban.common.model.PlayerStats;
import sh.pcx.hardcoreban.common.storage.BanStorage;
import sh.pcx.hardcoreban.common.storage.StorageException;
import sh.pcx.hardcoreban.common.testkit.DataServiceContract;

/** The test kit's {@link DataServiceContract} for a change to a player's data (lives, here). */
class PlayerWriteContractTest extends DataServiceContract {

    private static UUID player(int n) {
        return new UUID(0x9a7e, n);
    }

    /**
     * No: HardcoreBan announces nothing when the storage thread has saved a change. Its Discord
     * webhook and command hooks fire when the change is made (in {@code Enforcement}, before the
     * database has it), and {@link BanService.Listener} reports only changes read back from other
     * servers. So the contract's announcement test is skipped here on SQLite and MariaDB alike:
     * the contract always runs on SQLite, and {@code HARDCOREBAN_TEST_MYSQL_URL} does not reach it.
     */
    @Override
    protected boolean announces() {
        return false;
    }

    @Override
    protected void change(BanService service, int n) {
        service.updateStats(player(n), "Player" + n, stats -> stats.withLives(n, clock.get()));
    }

    @Override
    protected boolean cached(BanService service, int n) {
        return service.stats(player(n)).map(stats -> stats.lives() == n).orElse(false);
    }

    @Override
    protected int stored(BanStorage storage, int n) throws StorageException {
        return (int) storage.loadPlayers().stream()
                .filter(stats -> stats.uuid().equals(player(n)) && stats.lives() == n).count();
    }
}
