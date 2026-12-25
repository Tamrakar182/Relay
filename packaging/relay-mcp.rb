# The Homebrew formula. scripts/homebrew.sh fills in the version and the checksum.
class RelayMcp < Formula
  desc "MCP server that lets an AI assistant send things to your devices"
  homepage "https://github.com/Tamrakar182/Relay"
  url "https://github.com/Tamrakar182/Relay/releases/download/v@VERSION@/relay-mcp-@VERSION@-mac-arm64.zip"
  sha256 "@SHA256@"
  license "Apache-2.0"

  # The networking library inside is only built for these.
  depends_on arch: :arm64
  depends_on :macos
  depends_on "openjdk@21"

  def install
    (libexec/"bin").install "bin/relay-mcp"
    libexec.install "lib"
    prefix.install "THIRD_PARTY_LICENSES.txt"
    (bin/"relay-mcp").write_env_script libexec/"bin/relay-mcp", JAVA_HOME: Language::Java.java_home("21")
  end

  def caveats
    <<~EOS
      Pair it with Relay on your phone or computer:
        relay-mcp pair
      Then add it to your MCP client. For Claude Code:
        claude mcp add relay -- #{opt_bin}/relay-mcp serve --files ~/Shared --text
    EOS
  end

  test do
    ENV["RELAY_MCP_HOME"] = testpath/"home"
    request = {
      jsonrpc: "2.0", id: 1, method: "initialize",
      params: { protocolVersion: "2025-06-18", capabilities: {}, clientInfo: { name: "test", version: "1" } }
    }
    require "open3"
    Open3.popen2(bin/"relay-mcp", "serve") do |input, output, _|
      input.puts request.to_json
      input.flush
      assert_match "serverInfo", output.gets
    end
  end
end
