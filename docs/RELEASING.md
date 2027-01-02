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

For the Mac workflow to update [the Homebrew tap](https://github.com/Tamrakar182/homebrew-tap), add
a fine-grained token that may write the contents of `homebrew-tap` and nothing else:

```sh
gh secret set TAP_TOKEN
```

Also turn on **Settings, Advanced Security, Private vulnerability reporting**. The security policy
and bug form send people there.

## Each release

1. Test the real engine on Android, because CI doesn't. This uses every connected device, phones too:

   ```sh
   ./gradlew :transport:direct:assembleAndroidDeviceTest
   scripts/test-android.sh transport/direct/build/outputs/apk/androidTest/direct-androidTest.apk np.com.manjultamrakar.relay.transport.direct.test
   ```

   Set `versionName` in `gradle.properties` and give it a section in `CHANGELOG.md`, which becomes the
   release notes. Android's version code follows from the version.
2. Try the Mac files: `gh workflow run mac-app.yml`. CI doesn't build them.
3. When CI is green on `main`, tag that commit `v<version>` and push the tag. The Release workflow
   tests, builds and checks the Android app, and publishes the release.
   If a test that sometimes fails stops it (PROGRESS.md names them), start it again with
   `gh run rerun <run id> --failed`. Nothing is published until every step has passed.
4. When it is done, add the Mac files and update Homebrew, in one of two ways:
    - On your own Mac, in a few minutes: `git switch --detach v<version> && scripts/publish-mac.sh`
    - On GitHub, which can keep you waiting for a Mac:
      `gh workflow run mac-app.yml --ref v<version>`
5. Add the iPhone app from a Mac with Xcode: `git switch --detach v<version> && scripts/publish-ios.sh`. It uploads an
   unsigned `.ipa` and the source that AltStore and SideStore read.
6. Publish the SDK to Maven Central from a Mac, as described below.

Homebrew's files hold the checksums of those in the release. If you ever replace one by hand, run
`scripts/update-tap.sh` afterwards.

## Workflows

|               | Starts                          | Runs on |                                                                                 |
|---------------|---------------------------------|---------|---------------------------------------------------------------------------------|
| `ci.yml`      | Pushes to `main`, pull requests | Linux   | Engine, SDK on a simulated network, Android app                                 |
| `release.yml` | A `v*` tag                      | Linux   | Signs and publishes the Android app                                             |
| `mac-app.yml` | By hand                         | Mac     | All Mac tests, the files below that need a Mac, and Homebrew                    |

## What's in a release

| File                               | Made by       |                                                                                          |
|------------------------------------|---------------|------------------------------------------------------------------------------------------|
| `relay-<version>.apk`              | `release.yml` | The Android app                                                                          |
| `mapping-<version>.txt.gz`         | `release.yml` | Turns the app's crash reports back into readable ones                                    |
| `relay-<version>-mac-arm64.dmg`    | `mac-app.yml` | The Mac app, with its own Java. Not notarized: that needs a paid Apple developer account |
| `relay-cli-…zip`, `relay-mcp-…zip` | `mac-app.yml` | The command-line tool and MCP server. They need Java 21                                  |
| `relay-sdk-<version>.zip`          | `mac-app.yml` | The SDK as a Maven repository in a folder                                                |
| `relay-<version>.ipa`              | `publish-ios.sh` | The iPhone app, unsigned: the tool that installs it signs it                          |
| `altstore.json`                    | `publish-ios.sh` | Tells AltStore and SideStore about the version                                        |

To only build the Mac files, run
`scripts/build-native.sh macos-arm64 android-arm64 android-x86_64`, then `scripts/build-mac.sh`. Use
a JDK such as Temurin: Homebrew's can't make a Mac app that runs elsewhere.

macOS refuses versions below 1.0, so until then the Mac app calls itself 1.0.0.

`java scripts/Icons.java` draws the icon again, in every size and format.

## iPhone

The iOS targets are only there with `-Pios`, which the Xcode project passes, so other builds don't need Xcode. The SDK isn't
published for iOS. `scripts/build-ios.sh` makes the files in `build/ios/release` without uploading them.

The latest release must always have `altstore.json`, or the source stops working. Add the iPhone app to every release.

## Maven Central

The SDK is published from a Mac, because `relay-relaynet` contains the Mac library:

```sh
git switch --detach v<version>
scripts/build-native.sh macos-arm64 android-arm64 android-x86_64
./gradlew --no-configuration-cache publishToMavenCentral
```

Then check the deployment at [central.sonatype.com](https://central.sonatype.com/publishing/deployments)
and press **Publish**. A published version can't be changed or removed.

This needs `mavenCentralUsername`, `mavenCentralPassword`, `signingInMemoryKey` and
`signingInMemoryKeyPassword` in `~/.gradle/gradle.properties`.
