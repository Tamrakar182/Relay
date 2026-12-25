# Releasing

## Once: the signing key

Android only accepts updates signed with the same key. **If you lose it, people have to uninstall
and pair their devices again**, so keep a backup and its passwords somewhere other than this
computer.

```sh
keytool -genkeypair -v -keystore ~/relay-release.jks -alias relay -keyalg RSA -keysize 4096 -validity 10000
```

Give it to GitHub. The last three commands ask for the value, so it doesn't end up in your shell
history:

```sh
base64 -i ~/relay-release.jks | gh secret set RELAY_KEYSTORE_BASE64
gh secret set RELAY_KEYSTORE_PASSWORD
gh secret set RELAY_KEY_ALIAS      # relay
gh secret set RELAY_KEY_PASSWORD   # the same as the keystore password, unless you chose another
```

To sign on your own computer, create `keystore.properties` in the project folder. Git ignores it.

```properties
storeFile=/absolute/path/to/relay-release.jks
storePassword=...
keyAlias=relay
keyPassword=...
```

Without it, release builds are signed with the debug key: fine for testing, never for publishing.

Also turn on **Settings, Advanced Security, Private vulnerability reporting**. The security policy
and bug form send people there.

## Each release

1. Set the version in `build.gradle.kts` and give it a section in `CHANGELOG.md`, which becomes the
   release notes. Android's version code follows from the version.
2. Try the Mac files: `gh workflow run mac-app.yml`. CI doesn't build them.
3. When CI is green on `main`, tag that commit `v<version>` and push the tag. The Release workflow
   tests, builds and checks the Android app, and publishes the release.
4. Add the Mac files to it: `gh workflow run mac-app.yml --ref v<version>`.
5. Update Homebrew: `scripts/homebrew.sh` writes the formulas and the cask into `build/homebrew`,
   from `packaging`. Copy its folders into [the tap](https://github.com/Tamrakar182/homebrew-tap)
   and push. They hold the checksums of the files in the release, so do it again if those are ever
   replaced.

GitHub can keep you waiting for a Mac. Instead of step 4, build the files on your own, as described
below, and add them with `gh release upload v<version> build/release/*`.

## Workflows

|               | Starts                          | Runs on |                                                                                 |
|---------------|---------------------------------|---------|---------------------------------------------------------------------------------|
| `ci.yml`      | Pushes to `main`, pull requests | Linux   | Engine, SDK on a simulated network, Android app, the real engine on an emulator |
| `release.yml` | A `v*` tag                      | Linux   | Signs and publishes the Android app                                             |
| `mac-app.yml` | By hand                         | Mac     | All Mac tests, then the files below that need a Mac                             |

## What's in a release

| File                               | Made by       |                                                                                          |
|------------------------------------|---------------|------------------------------------------------------------------------------------------|
| `relay-<version>.apk`              | `release.yml` | The Android app                                                                          |
| `mapping-<version>.txt.gz`         | `release.yml` | Turns the app's crash reports back into readable ones                                    |
| `relay-<version>-mac-arm64.dmg`    | `mac-app.yml` | The Mac app, with its own Java. Not notarized: that needs a paid Apple developer account |
| `relay-cli-…zip`, `relay-mcp-…zip` | `mac-app.yml` | The command-line tool and MCP server. They need Java 21                                  |
| `relay-sdk-<version>.zip`          | `mac-app.yml` | The SDK as a Maven repository in a folder                                                |

To build the Mac files on your own Mac, run
`scripts/build-native.sh macos-arm64 android-arm64 android-x86_64`, then `scripts/build-mac.sh`. Use
a JDK such as Temurin: Homebrew's can't make a Mac app that runs elsewhere.

macOS refuses versions below 1.0, so until then the Mac app calls itself 1.0.0.

`java scripts/Icons.java` draws the icon again, in every size and format.

## Not set up

- **Maven Central.** It needs a namespace you can prove is yours: `com.tamrakar` requires owning
  tamrakar.com, while `io.github.tamrakar182` comes with the GitHub account. It also needs signed
  packages and a documentation jar for each. The licenses of the Go libraries inside
  `relay-relaynet` should go into it too; they are in `apps/THIRD_PARTY_LICENSES.txt`.
- **iPhone.** Neither the SDK nor the app has an iOS version.
