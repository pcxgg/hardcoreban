# Release checklist

What to check before tagging a release of HardcoreBan. The unit tests and the end-to-end suites
cover a lot, but some things only a person with the real setup can check. Tick it off for every
release, and note anything you skipped in the release notes. Task names are under
`./gradlew :hardcoreban-backend:`; Spigot tasks take `-PspigotJar=<spigot-26.3 jar>` (with
`-PspigotJarSha256`) or build Spigot with BuildTools once.

## Automated

- [ ] `./gradlew build` passes (unit tests, including `spigotTest`, and `verifyShadedJar` on both
      jars).
- [ ] The storage contract tests pass against MySQL or MariaDB, not only SQLite: set
      `HARDCOREBAN_TEST_MYSQL_URL=mysql://user:password@127.0.0.1:3306/hardcoreban_test` and run
      `./gradlew :hardcoreban-common:test`. Without it those tests are skipped, not passed.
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
- [ ] `plugwrightTestProxy`: a real Velocity in front of a lobby and two hardcore servers on one
      MariaDB; the Velocity jar connects and refuses a banned player both hardcore servers.
- [ ] Before a major release, or after a change to the cache or the storage thread: `e2eSoak` on
      Paper (`-Pplugwright.env=local`), 30 minutes, heap trend flat.

## By hand

- [ ] **Velocity `redirect-server`.** The proxy suite checks refusal only: with `redirect-server`
      set to a lobby, a banned player sent to a hardcore server lands on the lobby with the
      redirected message.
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
- [ ] **GitHub.** The CI workflow and the bootstrap-forks action go green on the release commit.

## Publishing

- [ ] The version in the root `build.gradle` and the `CHANGELOG.md` section agree.
- [ ] README and the SpigotMC page (`spigot-resource.bbcode`) describe what this release does.
- [ ] **Last, once the GitHub release exists**: announce it on api.pcx.sh from the pcx-api
      checkout (`node scripts/pcx.mjs release hardcoreban <version> --url <release page> ...`) and
      check `curl https://api.pcx.sh/v1/plugins/hardcoreban`. Never before the download exists.
