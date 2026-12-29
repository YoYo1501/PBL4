# UDP Share Screen (experimental Java branch)

Control stays on TCP/TLS 5000: HELLO, session, monitoring, chat, requests, view/control consent.
Screen images travel over UDP 5001. Both Admin and Client must run this branch. Existing TLS certificate pinning and consent remain; a freshly generated 256-bit per-share key is carried on the existing TLS control channel and used with AES-GCM for authenticated image fragments.

- UdpScreenFrames: serialize existing JPEG+metadata, split into chunks of at most 1024 bytes, authenticate each fragment; request ID, sequence, fragment index, total bytes are authenticated metadata. Maximum datagram 1200 bytes; max assembled frame 4 MiB.
- UdpScreenFrameSenderFactory: sends UDP datagrams without retransmission.
- UdpScreenFrameDataServer: consent-bound receiver, one in-flight frame per share; discards unauthorized, incomplete, replayed and stale packets, handles out-of-order fragments, skips deltas after a gap.
- ClientScreenShareService: JPEG/Delta frame still used; additionally forces a full frame about every second for recovery.
- Adaptive FPS still estimates local processing pressure, not remote packet loss or usable network throughput. This prototype has no receiver-side congestion control, FEC or dynamic bitrate. UDP may lose frames; physical LAN test is still required.
- Stop/revoke use the TCP/TLS control session; no automatic restart after reconnect.
- Run normal Admin/Client entry points with same hosts and fingerprint. UDP 5001 needs inbound firewall allowance only on the trusted LAN. Do not disable the firewall or expose externally.
- Fallback: use original feat/java-migration on both computers. No changes to original working tree.
