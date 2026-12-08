package sh.pcx.hardcoreban.common.service;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import sh.pcx.hardcoreban.common.model.Ban;
import sh.pcx.hardcoreban.common.model.BanMode;
import sh.pcx.hardcoreban.common.model.BanSource;
import sh.pcx.hardcoreban.common.model.DeathInfo;
import sh.pcx.hardcoreban.common.model.DeathRecord;
import sh.pcx.hardcoreban.common.model.LiftType;
import sh.pcx.hardcoreban.common.model.PlayerStats;

/**
 * On-disk copy of the writes the database has not accepted yet, so a ban issued while the
 * database is down survives a server restart. The file only exists while writes are stuck.
 */
public final class PendingJournal {

    /** The journal's name in the plugin's data folder. */
    public static final String FILE_NAME = "pending-writes.bin";

    private static final int MAGIC = 0x48434232; // "HCB2"
    /** 2 adds the changed fields to a player save; a format 1 save wrote the whole row. */
    private static final int FORMAT = 2;

    private final Path file;

    public PendingJournal(Path file) {
        this.file = file;
    }

    public Path file() {
        return file;
    }

    /**
     * Moves a journal that {@link #load} could not read out of the way, so the next save does not
     * overwrite it: to {@code <name>.unreadable-<now>} next to it.
     *
     * @return where it went
     */
    public Path setAside(long now) throws IOException {
        Path aside = file.resolveSibling(file.getFileName() + ".unreadable-" + now);
        Files.move(file, aside, StandardCopyOption.REPLACE_EXISTING);
        return aside;
    }

    public List<PendingOp> load() throws IOException {
        List<PendingOp> ops = new ArrayList<>();
        if (!Files.isRegularFile(file)) {
            return ops;
        }
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            int format;
            if (in.readInt() != MAGIC || (format = in.readInt()) < 1 || format > FORMAT) {
                throw new IOException("unrecognised journal format");
            }
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                ops.add(readOp(in, format));
            }
        }
        return ops;
    }

    /** Writes {@code ops} atomically; an empty list deletes the file. */
    public void save(List<PendingOp> ops) throws IOException {
        if (ops.isEmpty()) {
            Files.deleteIfExists(file);
            return;
        }
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
            out.writeInt(MAGIC);
            out.writeInt(FORMAT);
            out.writeInt(ops.size());
            for (PendingOp op : ops) {
                writeOp(out, op);
            }
        }
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void writeOp(DataOutputStream out, PendingOp op) throws IOException {
        switch (op) {
            case PendingOp.InsertBan insert -> {
                out.writeByte(1);
                writeBan(out, insert.ban());
            }
            case PendingOp.LiftBan lift -> {
                out.writeByte(2);
                writeBan(out, lift.ban());
                out.writeUTF(lift.type().name());
                out.writeLong(lift.liftedAt());
                writeString(out, lift.liftedBy());
                writeString(out, lift.reason());
            }
            case PendingOp.UpdateExpiry update -> {
                out.writeByte(3);
                writeBan(out, update.ban());
                out.writeLong(update.newExpiresAt());
            }
            case PendingOp.SavePlayer save -> {
                out.writeByte(4);
                PlayerStats s = save.stats();
                writeUuid(out, s.uuid());
                writeString(out, s.name());
                out.writeInt(s.lives());
                out.writeLong(s.livesUpdatedAt());
                out.writeInt(s.banLevel());
                out.writeLong(s.lastDeathAt());
                writeString(out, s.lastDeathCause());
                out.writeLong(s.lifeStartedAt());
                out.writeLong(s.longestSurvivalMs());
                out.writeInt(s.deaths());
                out.writeInt(s.bans());
                out.writeLong(s.firstJoinAt());
                out.writeBoolean(s.pluginSpectator());
                out.writeBoolean(s.returnPending());
                writeNullableBoolean(out, s.actionBar());
                writeNullableBoolean(out, s.bossBar());
                int changed = 0;
                for (PlayerStats.Field field : save.changed()) {
                    changed |= 1 << field.ordinal();
                }
                out.writeInt(changed);
            }
            case PendingOp.InsertDeath insert -> {
                out.writeByte(5);
                DeathRecord d = insert.death();
                writeUuid(out, d.uuid());
                writeString(out, d.name());
                out.writeLong(d.diedAt());
                writeDeath(out, d.death());
                writeString(out, d.category());
                writeString(out, d.killer());
                out.writeBoolean(d.killerUuid() != null);
                if (d.killerUuid() != null) {
                    writeUuid(out, d.killerUuid());
                }
                out.writeBoolean(d.killerRewarded());
                out.writeInt(d.livesLeft());
                out.writeBoolean(d.banned());
                out.writeBoolean(d.combatLog());
                out.writeLong(d.survivalMs());
            }
        }
    }

    private static PendingOp readOp(DataInputStream in, int format) throws IOException {
        int kind = in.readByte();
        return switch (kind) {
            case 1 -> new PendingOp.InsertBan(readBan(in));
            case 2 -> new PendingOp.LiftBan(readBan(in), LiftType.parse(in.readUTF()), in.readLong(),
                    readString(in), readString(in));
            case 3 -> new PendingOp.UpdateExpiry(readBan(in), in.readLong());
            // Arguments are evaluated left to right, matching the write order.
            case 4 -> {
                PlayerStats stats = new PlayerStats(readUuid(in), readString(in), in.readInt(),
                        in.readLong(), in.readInt(), in.readLong(), readString(in), in.readLong(), in.readLong(),
                        in.readInt(), in.readInt(), in.readLong(), in.readBoolean(), in.readBoolean(),
                        readNullableBoolean(in), readNullableBoolean(in));
                if (format < 2) {
                    yield new PendingOp.SavePlayer(stats);
                }
                int mask = in.readInt();
                Set<PlayerStats.Field> changed = EnumSet.noneOf(PlayerStats.Field.class);
                for (PlayerStats.Field field : PlayerStats.Field.values()) {
                    if ((mask & (1 << field.ordinal())) != 0) {
                        changed.add(field);
                    }
                }
                yield new PendingOp.SavePlayer(stats, changed);
            }
            case 5 -> new PendingOp.InsertDeath(new DeathRecord(readUuid(in), readString(in), in.readLong(),
                    readDeath(in), readString(in), readString(in), in.readBoolean() ? readUuid(in) : null,
                    in.readBoolean(), in.readInt(), in.readBoolean(), in.readBoolean(), in.readLong()));
            default -> throw new IOException("unknown journal entry type " + kind);
        };
    }

    private static void writeBan(DataOutputStream out, Ban ban) throws IOException {
        writeUuid(out, ban.uuid());
        writeString(out, ban.name());
        out.writeLong(ban.createdAt());
        out.writeLong(ban.expiresAt());
        out.writeUTF(ban.source().name());
        out.writeUTF(ban.mode().name());
        out.writeInt(ban.banLevel());
        writeString(out, ban.reason());
        writeString(out, ban.bannedBy());
        writeDeath(out, ban.death());
    }

    private static Ban readBan(DataInputStream in) throws IOException {
        return new Ban(readUuid(in), readString(in), in.readLong(), in.readLong(),
                BanSource.parse(in.readUTF()), BanMode.parse(in.readUTF()), in.readInt(), readString(in),
                readString(in), readDeath(in));
    }

    private static void writeDeath(DataOutputStream out, DeathInfo death) throws IOException {
        out.writeBoolean(death != null);
        if (death != null) {
            writeString(out, death.cause());
            writeString(out, death.world());
            out.writeDouble(death.x());
            out.writeDouble(death.y());
            out.writeDouble(death.z());
        }
    }

    private static DeathInfo readDeath(DataInputStream in) throws IOException {
        if (!in.readBoolean()) {
            return null;
        }
        return new DeathInfo(readString(in), readString(in), in.readDouble(), in.readDouble(), in.readDouble());
    }

    private static void writeUuid(DataOutputStream out, UUID uuid) throws IOException {
        out.writeLong(uuid.getMostSignificantBits());
        out.writeLong(uuid.getLeastSignificantBits());
    }

    private static UUID readUuid(DataInputStream in) throws IOException {
        return new UUID(in.readLong(), in.readLong());
    }

    private static void writeNullableBoolean(DataOutputStream out, Boolean value) throws IOException {
        out.writeByte(value == null ? -1 : value ? 1 : 0);
    }

    private static Boolean readNullableBoolean(DataInputStream in) throws IOException {
        int value = in.readByte();
        return value < 0 ? null : value != 0;
    }

    private static void writeString(DataOutputStream out, String text) throws IOException {
        out.writeBoolean(text != null);
        if (text != null) {
            out.writeUTF(text);
        }
    }

    private static String readString(DataInputStream in) throws IOException {
        return in.readBoolean() ? in.readUTF() : null;
    }
}
