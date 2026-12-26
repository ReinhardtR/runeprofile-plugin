# AGENTS.md

- When a change needs a try in the game, don't only give a `runClient` command:
  the user tests on a Windows PC. Run `./gradlew devClientZip`, copy the zip to
  `~/Downloads` and give its full path, with what to click and what to expect.
  Steps for the PC are in [docs/dev-client.md](docs/dev-client.md).
- Don't mention Patreon or paid perks in the plugin. RuneLite doesn't allow it.
