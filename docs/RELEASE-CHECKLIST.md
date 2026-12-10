# Release checklist

What to check before tagging a release of HardcoreBan. The unit tests and the end-to-end suites
cover a lot, but some things only a person with the real setup can check. Tick it off for every
release, and note anything you skipped in the release notes. Task names are under
`./gradlew :hardcoreban-backend:`; Spigot tasks take `-PspigotJar=<spigot-26.3 jar>` (with
`-PspigotJarSha256`) or build Spigot with BuildTools once.

## Automated

- [ ] `./gradlew build` passes (unit tests, including `spigotTest`, and `verifyShadedJar` on both
      jars: no MySQL Connector/J or other GPL code, the Velocity jar's MariaDB Connector/J
      byte-identical to the published artifact, `THIRD-PARTY-NOTICES.txt` up to date; and
      `verifyLicenceCheck`, which proves that check still catches those faults). Read the notices in
      both jars after a dependency change.
- [ ] The storage contract tests pass against MySQL or MariaDB, not only SQLite: set
      `HARDCOREBAN_TEST_MYSQL_URL=mysql://user:password@127.0.0.1:3306/hardcoreban_test` and run
      `./gradlew :hardcoreban-common:test :hardcoreban-velocity:test`. Without it those tests are
      skipped, not passed. Run it once against MySQL 8 or later and once against MariaDB: the
      Velocity module's `BundledDriverStorageTest` goes through the bundled MariaDB Connector/J.
- [ ] The end-to-end suites pass with the error watcher on (no `-Pplugwright.errorWatcher=false`)
      and the menu snapshot unchanged or updated on purpose:
      `plugwrightTest`, `plugwrightTestFolia`, `plugwrightTestSpigot` (core specs, smoke, menus),
      `plugwrightTestFeatures`, `plugwrightTestFeaturesFolia`, `plugwrightTestFeaturesSpigot`
      (lives, combat log, displays, revive, spectator mode) and `plugwrightTestHardcore`
      (`hardcore=true`).
- [ ] `e2eFuzz`: the GUI fuzzer finds nothing in the admin menu (`/hcb gui` and each ban's menu)
      on Paper, Folia and Spigot.
- [ ] `e2eLoad`: 25 bots for 2 minutes pass on Paper, Folia and Spigot.
- [ ] `e2eMatrix -Pe2eJava21Home=<JDK 21>` with the six Spigot jars (`-Pspigot1211Jar`,
      `-Pspigot1214Jar`, `-Pspigot12111Jar`, `-Pspigot2612Jar`, `-Pspigot262Jar`, `-PspigotJar`):
      the smoke suite passes on every row, Paper 1.21.1 to 26.3, Folia 1.21.4 to 26.3, Spigot
      1.21.1 to 26.3. A row left out is a version this release does not claim to have tested.
- [ ] `plugwrightTestProxy -Pe2eJava21Home=<JDK 21> -Pspigot1214Jar=<Spigot 1.21.4 jar>`, with
      the MariaDB the kit starts (not `-Pe2eProxyDbExternal`): `proxyVelocity` (modern forwarding,
      Paper and Folia 26.3) refuses a banned player both hardcore servers; `proxyVelocity1214`
      (legacy forwarding, Spigot and Paper 1.21.4, `redirect-server: "lobby"`) sends a banned
      player who joins to the lobby with the redirected message. Both networks must run; the
      task warns when it leaves one out.
- [ ] The real-client tests pass (the real Minecraft 26.3 client through the screenshot kit,
      checked out next to this repository as `../screenshot-kit` or given with
      `-PscreenshotKit=<dir>`; local only, never in CI): `e2eClientSmoke` opens every menu of
      `src/test/e2e/client/menus.json`, `hud.json` and the crawler's map with no kick and no
      client or server error, and `e2eClientVisual` finds every picture the same as its approved
      image in `src/test/e2e/client-snapshots/`. After an intended change, read
      `build/reports/real-client/visual/*/visual/visual-report.md` and each `diff.png`, approve
      with `e2eClientVisual -PclientUpdate` and commit the images with the change. A display
      other than `:98` with `-Pe2eClientDisplay=:<n>`.
- [ ] Before a major release, or after a change to the cache or the storage thread: `e2eSoak` on
      Paper (`-Pplugwright.env=local`), 30 minutes, heap trend flat.

## By hand

- [ ] **PlaceholderAPI.** With PlaceholderAPI installed, the placeholders answer, and the plugin
      starts cleanly without it too.
- [ ] **Floodgate.** A Bedrock player through Geyser and Floodgate is banned and refused like a
      Java player.
- [ ] **The Discord webhook.** Point `webhooks` at a test channel: one message per event that is
      switched on, with no mentions, and nothing when it is off.
- [ ] **The PCX service.** On a test server with internet access: the start-up check is silent
      when there is nothing to say; `/hcb changelog`, `/hcb language download <code>` and
      `/hcb report` (only `confirm` sends) work against api.pcx.sh. With `service.enabled: false`
      nothing reaches the service. (The e2e servers only ever reach a local stand-in.)
- [ ] **GitHub.** The CI workflow and the bootstrap-forks action go green on the release commit:
      `build` (with the test kit, cloned with the `PLUGWRIGHT_KIT_KEY` deploy key) and
      `build-without-test-kit`. A "Test kit skipped" notice on `build` means the secret is missing.

## Publishing

- [ ] The version in the root `build.gradle` and the `CHANGELOG.md` section agree.
- [ ] The release has the two jars and `mariadb-java-client-<version>-sources.jar` (the source of
      the driver the Velocity jar carries; the LGPL wants it published with the jar).
- [ ] README and the SpigotMC page (`spigot-resource.bbcode`) describe what this release does.
- [ ] **Last, once the GitHub release exists**: announce it on api.pcx.sh from the pcx-api
      checkout (`node scripts/pcx.mjs release hardcoreban <version> --url <release page> ...`) and
      check `curl https://api.pcx.sh/v1/plugins/hardcoreban`. Never before the download exists.
