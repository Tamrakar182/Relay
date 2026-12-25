# The Homebrew formula. scripts/homebrew.sh fills in the version and the checksum.
class RelayCli < Formula
  desc "Sends files, text and the clipboard straight between your own devices"
  homepage "https://github.com/Tamrakar182/Relay"
  url "https://github.com/Tamrakar182/Relay/releases/download/v@VERSION@/relay-cli-@VERSION@-mac-arm64.zip"
  sha256 "@SHA256@"
  license "Apache-2.0"

  # The networking library inside is only built for these.
  depends_on arch: :arm64
  depends_on :macos
  depends_on "openjdk@21"

  def install
    (libexec/"bin").install "bin/relay"
    libexec.install "lib"
    prefix.install "THIRD_PARTY_LICENSES.txt"
    (bin/"relay").write_env_script libexec/"bin/relay", JAVA_HOME: Language::Java.java_home("21")
  end

  test do
    assert_match "Usage: relay", shell_output("#{bin}/relay help")
  end
end
