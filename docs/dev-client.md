# Testing on another PC

`./gradlew devClientZip` packs a full RuneLite client with the plugin loaded into
`build/dev/runeprofile-dev-client.zip`. It talks to the production API.

On Windows, with RuneLite installed:

1. Unzip it and double-click `start.bat`.
2. For a Jagex account, do this once first: open "RuneLite (configure)", add
   `--insecure-write-credentials` to the client arguments, and start RuneLite
   through the Jagex Launcher. That writes `.runelite/credentials.properties` in
   your user folder, which the dev client logs in with.

Anyone with that file can get into the account. Delete it when you're done, and
remove the argument. Never put it in the zip.
