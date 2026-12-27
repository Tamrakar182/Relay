cask "relay-app" do
  version "@VERSION@"
  sha256 "@SHA256@"

  url "https://github.com/Tamrakar182/Relay/releases/download/v#{version}/relay-#{version}-mac-arm64.dmg"
  name "Relay"
  desc "Sends files, text and the clipboard straight between your own devices"
  homepage "https://github.com/Tamrakar182/Relay"

  depends_on arch: :arm64
  depends_on macos: :ventura

  app "Relay.app"

  uninstall quit: "np.com.manjultamrakar.relay.app"

  zap launchctl: [
        "com.tamrakar.relay.app",
        "np.com.manjultamrakar.relay.app",
      ],
      trash:     [
        "~/.relay-app",
        "~/Library/LaunchAgents/com.tamrakar.relay.app.plist",
        "~/Library/LaunchAgents/np.com.manjultamrakar.relay.app.plist",
      ]

  caveats <<~EOS
    Apple hasn't checked this app, so macOS blocks it the first time. Allow it under
      System Settings > Privacy & Security > Open Anyway
  EOS
end
