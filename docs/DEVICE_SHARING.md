# Device sharing

Cameo for Android TV and Android phones offers direct sharing on the same private IPv4 Wi-Fi or Ethernet network. Watch Together can also use an optional HTTPS relay. Select the intended viewing profile and open **Library → Device sharing** on both devices. Create a fresh invite for each connection.

## Library sync

1. Select the profile you want to sync on each device.
2. On one device select **Create a library sync code**.
3. On the other device select **Enter a library sync code**. Enter the code before it expires.
4. Both devices choose whether to include shared household playlists. Wait for Cameo to confirm the exchange.

The exchange includes recent progress for identified movies and episodes and catalog watchlist entries. Household playlists with only catalog entries are included when both devices explicitly opt in. Playlist order is retained. Catalog edits and deletions are merged against the last exchange, with a deterministic choice if both devices change the same entry. Each device keeps its own accounts, profile names, file paths, downloads, cloud identifiers, custom add-on entries, and mixed or file-based playlists. Progress is bounded by the receiving device’s recent-list capacity.

## Watch Together

1. Open the exact movie or episode on the host. The video can keep playing while you open **Device sharing**.
2. Select **Host Watch Together**, name the room and share its private code with one guest.
3. The guest selects **Join Watch Together**, enters the code and explicitly chooses their own source for the title.
4. Use copies with comparable runtimes and normal playback speed. The guest follows the host’s play, pause and seek state. Use **Leave Watch Together** to regain independent playback.

The room shares title identity and playback timing. It does not transmit video, subtitles, accounts, or playback links. Keep the invite private. It expires after two minutes and can be used by one peer. Kids profiles cannot use device sharing.

## Compatibility

The current Android apps support direct sharing on a private local network and Watch Together through an optional HTTPS relay. The available historical Windows and macOS builds do not support this protocol.

For a compatible client implementation, the wire protocol uses prefix CS1 for library or CW1 for Watch Together, followed by Crockford Base32 encoding of the 4-byte IPv4 address, 2-byte network-order port, and 16-byte random shared secret. Invitations are bearer credentials. Both peers exchange the ASCII version identifier CAMEO-LAN-1, one purpose byte (1 for library, 2 for room), and independent 16-byte random challenges. The version, purpose, client challenge and host challenge bind both directional AES-256-GCM keys derived with HMAC-SHA-256. Direction-specific keys use distinct derivation labels, and a 12-byte nonce consists of four zero bytes followed by an independent network-order 64-bit frame counter starting at zero for each sender. A 4-byte network-order length precedes each encrypted frame. Each peer proves it knows the invite secret before the application exchanges data. See the implementation for schema and bounds.

## Optional Watch Together between homes

A trusted operator can run the included [HTTPS relay](../scripts/cameo-watch-relay.py). The relay is optional. Direct local rooms and library sync still use the local network.

1. Run the relay on a machine the host and guest can reach. Prepare a TLS certificate and private key for its hostname. Both Android devices must trust the certificate chain. The relay listens only on loopback by default.
2. Provide an unpredictable 32–256 character creation token in the `CAMEO_RELAY_CREATE_TOKEN` environment variable. Use URL-safe characters. Keep the token and TLS private key outside the project and share the creation token only with authorized hosts.
3. Start the service on the intended interface. For example:

   ```sh
   python3 scripts/cameo-watch-relay.py --bind YOUR_RELAY_BIND_ADDRESS --port 8443 --cert /secure/cert-chain.pem --key /secure/private-key.pem
   ```

   Replace the example bind address with an address assigned to the server. Use a hostname and port reachable from both networks. The HTTPS origin must serve Cameo’s relay endpoints at the root. Opening the relay address in a browser with `/v1/status` appended returns the protocol version when TLS and routing are working.
4. On the host, open **Device sharing → Watch Together relay settings** and enter the HTTPS origin and the creation token. Cameo checks the HTTPS endpoint and saves the token on that profile’s device.
5. Start the exact title, choose **Host Watch Together → Different homes · HTTPS relay**, and copy the private invite to your guest. The guest enters the invite in **Join Watch Together** and confirms the relay address. They need their own playback source, while the creation token remains with the host.

The relay holds short-lived packet queues in memory. It can see network addresses, which seats exchange packets, and the timing and size of packets. The application’s separate end-to-end key stays in the invite and is never sent to the relay. Title information, playback times, subtitles, media, source links, and provider credentials are unavailable to the relay. Stopping the relay ends its rooms. The code expires after two minutes and a room has at most two viewers.

This project supplies the relay implementation and a local HTTPS fixture. It supplies no public hosted endpoint. The included fixture can be run with:

```sh
python3 -B scripts/test-cameo-watch-relay.py --openssl /path/to/openssl -v
```
