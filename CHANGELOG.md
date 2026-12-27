# Changelog

## 0.2.0

- Packages, Maven coordinates and app IDs now start with `np.com.manjultamrakar.relay`. Change the imports and the dependency group.
- The SDK is on Maven Central.
- The apps use the new name to recognise each other, so they can't connect to version 0.1.0. Update every device. Android installs the app as a new one: remove the old one and pair again.

## 0.1.0

First version: identity, pairing, permissions, messaging, RPC, streams, versioned services and resumable transfers over direct QUIC connections, found through the local network or Tailcat. Messages can be saved and delivered later. Clipboard sharing. Pairing with devices nearby by comparing digits. On Android, whole folders can be sent and received files saved to shared storage. Includes a command-line tool, an MCP server and an example app for desktop and Android.
