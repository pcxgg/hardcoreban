package sh.pcx.hardcoreban.common.model;

/** Where and how a player died. */
public record DeathInfo(String cause, String world, double x, double y, double z) {
}
