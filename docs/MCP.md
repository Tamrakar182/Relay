# MCP server

`apps/mcp` lets an AI assistant see your paired devices and, if you allow it, send to them. It uses
the official Kotlin MCP SDK over standard input and output. It is a program of its own: no SDK
module depends on it.

## Set up

    brew install tamrakar182/tap/relay-mcp
    relay-mcp pair

Or build it with `./gradlew :apps:mcp:installDist`, which puts it at
`apps/mcp/build/install/relay-mcp/bin/relay-mcp`.

`pair` prints a code to paste into Relay on your phone or computer. With a code from there, use
`relay-mcp pair <code>`. The server has an identity of its own (`~/.relay-mcp`), so it's paired
separately from the Relay app and can be removed separately.

Then tell your MCP client to run:

    relay-mcp serve --files ~/Shared --text

In Claude Code, that is `claude mcp add relay -- relay-mcp serve --files ~/Shared --text`.

To reach devices on other networks over your Tailscale network, run `relay-mcp login` once and open the
link it prints. Then add `--tailscale` to `serve`. For Headscale, add `--tailscale-server <url>` to
both. An auth key in `RELAY_TAILSCALE_KEY` replaces the link.

Only one copy runs per identity. Another needs its own `RELAY_MCP_HOME`, and pairing.

## What it may do

| Option             | Tools                                                                                                                                                          |
|--------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Always             | `relay_list_devices`, `relay_get_status`, `relay_get_capabilities`, `relay_test_connection`, `relay_get_transfers`, `relay_get_diagnostics`, `relay_get_trace` |
| `--text`           | `relay_send_text`                                                                                                                                              |
| `--files <folder>` | `relay_send_file`, `relay_pause_transfer`, `relay_resume_transfer`                                                                                             |

Tools that aren't allowed aren't offered.

- Each send is confirmed by you, in a question your MCP client shows. If the client can't ask,
  nothing is sent. `--no-ask` turns the question off.
- Files are sent only from the folders you name, judged by where a path really leads, so `..` and
  links don't get out. Every refusal reads the same, so it can't be used to find out what exists.
- It can't read the clipboard, receive files or run commands. Paired devices get no permissions on
  it.
- Diagnostics hold no names, addresses or contents. The assistant does see device names, the names
  of files it sends and the allowed folders.
