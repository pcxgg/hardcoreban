package sh.pcx.hardcoreban.common.service;

import java.util.UUID;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanSource;
import sh.pcx.hardcoreban.common.service.BanService.Access;
import sh.pcx.hardcoreban.common.storage.BanStorage;
import sh.pcx.hardcoreban.common.storage.StorageException;
import sh.pcx.hardcoreban.common.testkit.DataServiceContract;

/**
 * The test kit's {@link DataServiceContract} for a new ban: enforced at once, in the database
 * after the next round, never lost while the database is down.
 *
 * <p>The other writes of {@link BanService} do not run under the contract, which needs a change
 * that stands on its own (one queued write, no earlier state). Lifting a ban and changing its end
 * act on a ban that must be in the cache first, so each makes two writes (the ban and the change)
 * or none while the database has never been read; and a recorded death is never read back from
 * the cache. Their queueing, retry and journal are the ban's own code path; {@link BanServiceTest}
 * covers what is particular to them.
 */
class BanWriteContractTest extends DataServiceContract {

    private static UUID player(int n) {
        return new UUID(0xba7, n);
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
        service.ban(Ban.simple(player(n), "Player" + n, clock.get() + n, Ban.PERMANENT, BanSource.ADMIN, "contract",
                "Console"));
    }

    @Override
    protected boolean cached(BanService service, int n) {
        return service.check(player(n)).access() == Access.BANNED;
    }

    @Override
    protected int stored(BanStorage storage, int n) throws StorageException {
        int active = (int) storage.loadActiveBans().stream().filter(ban -> ban.uuid().equals(player(n))).count();
        int history = storage.history(player(n), 10).size();
        // Once written: one active row and one history entry, never a second of either.
        return active == history ? active : -1;
    }
}
