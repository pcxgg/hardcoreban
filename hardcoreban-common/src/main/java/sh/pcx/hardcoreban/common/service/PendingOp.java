package sh.pcx.hardcoreban.common.service;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.DeathRecord;
import sh.pcx.hardcoreban.common.model.LiftType;
import sh.pcx.hardcoreban.common.model.PlayerStats;
import sh.pcx.hardcoreban.common.storage.BanStorage;
import sh.pcx.hardcoreban.common.storage.StorageException;

/**
 * A write that has been applied to the in-memory cache but not yet confirmed by the
 * database. Ops are replayed in order and every one is idempotent, so a retry after an
 * ambiguous failure is safe.
 */
public sealed interface PendingOp {

    void apply(BanStorage storage) throws StorageException;

    String describe();

    record InsertBan(Ban ban) implements PendingOp {
        @Override
        public void apply(BanStorage storage) throws StorageException {
            storage.insertBan(ban);
        }

        @Override
        public String describe() {
            return "ban of " + ban.name();
        }
    }

    record LiftBan(Ban ban, LiftType type, long liftedAt, String liftedBy, String reason) implements PendingOp {
        @Override
        public void apply(BanStorage storage) throws StorageException {
            storage.liftBan(ban, type, liftedAt, liftedBy, reason);
        }

        @Override
        public String describe() {
            return "unban of " + ban.name();
        }
    }

    record UpdateExpiry(Ban ban, long newExpiresAt) implements PendingOp {
        @Override
        public void apply(BanStorage storage) throws StorageException {
            storage.updateExpiry(ban, newExpiresAt);
        }

        @Override
        public String describe() {
            return "ban change of " + ban.name();
        }
    }

    /** @param changed the fields this change touched; only those are written over the row */
    record SavePlayer(PlayerStats stats, Set<PlayerStats.Field> changed) implements PendingOp {
        public SavePlayer {
            changed = changed.isEmpty() ? Set.of() : Collections.unmodifiableSet(EnumSet.copyOf(changed));
        }

        /** Every field: the whole row. */
        public SavePlayer(PlayerStats stats) {
            this(stats, EnumSet.allOf(PlayerStats.Field.class));
        }

        @Override
        public void apply(BanStorage storage) throws StorageException {
            storage.savePlayer(stats, changed);
        }

        @Override
        public String describe() {
            return "player data of " + stats.name();
        }
    }

    record InsertDeath(DeathRecord death) implements PendingOp {
        @Override
        public void apply(BanStorage storage) throws StorageException {
            storage.insertDeath(death);
        }

        @Override
        public String describe() {
            return "death of " + death.name();
        }
    }
}
