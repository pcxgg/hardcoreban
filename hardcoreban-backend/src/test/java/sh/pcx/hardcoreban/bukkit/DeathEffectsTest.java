package sh.pcx.hardcoreban.bukkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.LightningStrike;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockbukkit.mockbukkit.world.WorldMock;

/** Cosmetic lightning and the lives prefix in the player list. */
class DeathEffectsTest extends PluginTestSupport {

    /** MockBukkit does not implement lightning; this world records where it would strike. */
    static final class LightningWorld extends WorldMock {
        final List<Location> strikes = new ArrayList<>();

        LightningWorld(String name) {
            super(Material.GRASS_BLOCK, 64);
            setName(name);
        }

        @Override
        public LightningStrike strikeLightningEffect(Location location) {
            strikes.add(location.clone());
            return null;
        }
    }

    private LightningWorld arena;

    private void configure(String... edits) throws IOException {
        arena = new LightningWorld("arena");
        server.addWorld(arena);
        restartWithConfig(config -> {
            String out = config.replace("hardcore-worlds:\n    - \"world\"", "hardcore-worlds:\n    - \"world\"\n    - \"arena\"");
            for (int i = 0; i < edits.length; i += 2) {
                assertTrue(out.contains(edits[i]), "config.yml contains " + edits[i]);
                out = out.replace(edits[i], edits[i + 1]);
            }
            return out;
        });
        awaitLoaded();
    }

    private PlayerMock inArena(String name) {
        PlayerMock player = join(name);
        await(name + "'s record", () -> plugin.service().stats(player.getUniqueId()).isPresent());
        player.teleport(new Location(arena, 10, 70, 10));
        return player;
    }

    @Test
    void lightningStrikesWhereADeathBans() throws IOException {
        configure("    on-ban: false", "    on-ban: true");
        PlayerMock alice = inArena("Alice");

        alice.setHealth(0);

        assertTrue(banned(alice.getUniqueId()));
        assertEquals(1, arena.strikes.size());
        assertEquals(10, arena.strikes.get(0).getX(), 0.001);
        assertEquals(70, arena.strikes.get(0).getY(), 0.001);
    }

    @Test
    void lightningOnALostLifeIsSeparate() throws IOException {
        configure("lives:\n  enabled: false", "lives:\n  enabled: true",
                "    on-life-lost: false", "    on-life-lost: true");
        PlayerMock alice = inArena("Alice");

        alice.setHealth(0);
        assertEquals(1, arena.strikes.size(), "a life lost strikes");
        alice.respawn();
        alice.teleport(new Location(arena, 0, 70, 0));
        alice.setHealth(0);
        alice.respawn();
        alice.teleport(new Location(arena, 0, 70, 0));
        alice.setHealth(0);

        assertTrue(banned(alice.getUniqueId()));
        assertEquals(2, arena.strikes.size(), "the banning death does not, as on-ban is off");
    }

    @Test
    void noLightningByDefault() throws IOException {
        configure();
        PlayerMock alice = inArena("Alice");
        alice.setHealth(0);
        assertTrue(banned(alice.getUniqueId()));
        assertEquals(List.of(), arena.strikes);
    }

    @Test
    void thePlayerListShowsLivesAndIsResetOnDisable() throws IOException {
        configure("lives:\n  enabled: false", "lives:\n  enabled: true",
                "    player-list: false", "    player-list: true");
        PlayerMock alice = inArena("Alice");
        server.getScheduler().performTicks(21);
        assertEquals("3❤ Alice", plain(alice.playerListName()));

        alice.setHealth(0);
        alice.respawn();
        server.getScheduler().performTicks(21);
        assertEquals("2❤ Alice", plain(alice.playerListName()));

        server.getPluginManager().disablePlugin(plugin);
        assertEquals("Alice", alice.getPlayerListName());
    }

    @Test
    void thePlayerListIsLeftAloneByDefault() throws IOException {
        configure("lives:\n  enabled: false", "lives:\n  enabled: true");
        PlayerMock alice = inArena("Alice");
        server.getScheduler().performTicks(21);
        assertEquals("Alice", alice.getPlayerListName());
    }
}
