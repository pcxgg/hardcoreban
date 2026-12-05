package sh.pcx.hardcoreban.common.model;

import java.util.UUID;

/** A player the ban database has seen before. */
public record KnownPlayer(UUID uuid, String name) {
}
