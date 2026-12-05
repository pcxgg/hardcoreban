package sh.pcx.hardcoreban.common.model;

/**
 * One row of the ban history: the ban as issued plus, once it ended, how it ended.
 *
 * @param id         history row id
 * @param ban        the ban as issued (including death details for death bans)
 * @param liftedAt   when the ban ended, null while it is still active
 * @param liftedBy   who lifted it, null for expiry
 * @param liftReason why it was lifted, may be null
 * @param liftType   how it ended, null while it is still active
 */
public record HistoryEntry(long id, Ban ban, Long liftedAt, String liftedBy, String liftReason,
                           LiftType liftType) {

    public boolean isOpen() {
        return liftedAt == null;
    }
}
