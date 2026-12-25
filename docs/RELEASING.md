# Releasing

## Once

1. On GitHub, turn on **Settings, Advanced Security, Private vulnerability reporting**. The security policy and bug form send people there.
2. Create the Android signing key and keep it, with its password, somewhere safe. Without it, installed apps can't be updated.

       keytool -genkeypair -keystore relay.jks -alias relay -keyalg RSA -keysize 4096 -validity 10000

3. Add it to the repository as secrets:

       base64 -i relay.jks | gh secret set ANDROID_KEYSTORE_BASE64
       gh secret set ANDROID_KEYSTORE_PASSWORD
       gh secret set ANDROID_KEY_ALIAS --body relay
       gh secret set ANDROID_KEY_PASSWORD

   Without them, a release has no Android app.

## Each time

1. Set the version in `build.gradle.kts` and give it a section in `CHANGELOG.md`, which becomes the release notes.
2. Try it: **Actions, Release, Run workflow** builds every file without making a release.
3. Push a tag:

       git tag v0.1.0 && git push origin v0.1.0

4. The workflow tests, builds and drafts a release. Install the files from the draft, then publish it.

To build the same files on a Mac, run `scripts/build-native.sh macos-arm64 android-arm64 android-x86_64`, then `scripts/build-release.sh`. Use a JDK such as Temurin: Homebrew's can't make a Mac app that runs elsewhere.

## What's in a release

| File | |
|---|---|
| `Relay-<version>-macos-arm64.dmg` | The Mac app, with its own Java. Not notarized: that needs a paid Apple developer account |
| `Relay-<version>-android.apk` | The Android app |
| `relay-cli-…zip`, `relay-mcp-…zip` | The command-line tool and MCP server. They need Java 21 |
| `relay-sdk-<version>.zip` | The SDK as a Maven repository in a folder |

macOS refuses versions below 1.0, so until then the Mac app calls itself 1.0.0.

## Not set up

Maven Central. It needs a verified namespace (`com.tamrakar` requires owning tamrakar.com), signed packages, and a project address and developer in their description. It also asks for the licenses of the Go libraries inside `relay-relaynet`, which are in `apps/THIRD_PARTY_LICENSES.txt`.
