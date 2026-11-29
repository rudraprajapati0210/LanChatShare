# LanChatShare: Public Mode (Remote Chat and File Sharing). Agent Plan

Save this file in the app repo as `docs/APP_SPEC.md`. It is the ONLY file the agent needs. It contains the rules, the full spec, 14 numbered phases, and a progress log at the very end that the agent edits to remember where it is.

---

## HOW THE OWNER USES THIS FILE (human instructions)

Start a session with exactly this, changing only the number:

> Read docs/APP_SPEC.md and do Phase 1.

After a usage limit resets, or whenever a phase was left unfinished, say:

> Read docs/APP_SPEC.md and continue.

(The agent then resumes the unfinished phase from the progress log. It never starts the next phase on its own.)

To move on after a phase is marked done, say: `Read docs/APP_SPEC.md and do Phase N.`

Phases 1 to 6 need no server. Phases 7 to 14 need the directory server, or the fake client that Phase 7 builds. The server has its own file (`SERVER_SPEC.md`) for a separate repo.

---

## 0. AGENT RULES (read this section first, every single session)

1. **Session start checklist.** Read this whole file. Read the PROGRESS LOG at the end. Run `git status` and `git log -5`. Run the existing tests. Then work out which phase you are doing: the one the owner named, or, if told "continue", the phase marked IN PROGRESS.
2. **Only the named phase.** Do not start the next phase, do not add extra features, do not refactor finished phases. If the named phase is already DONE, say so and stop.
3. **Dependencies.** If the phase's "Depends on" phases are not DONE in the progress log, stop and tell me.
4. **LAN mode must keep working unchanged.** Run the existing tests (and add tests) before finishing a phase.
5. **Small steps, small commits.** Commit after every meaningful sub-step with a clear message. Never leave the project in a non-building state at the end of a session.
6. **Usage-limit protocol.** I have a usage limit that resets about every 5 hours, so you may be cut off at any time. After EVERY sub-step: commit, then update the PROGRESS LOG (tick the sub-step, note decisions). If you feel you are running low, stop at a clean point, commit, and write a precise handoff note ("stopped after sub-step X, next is Y, uncommitted work: none").
7. **You cannot test on real phones.** Where a phase needs real devices, build the APK (or give me the exact build command), give me a short numbered test script, and mark the phase `BUILT, AWAITING MY TEST`. After I paste results, record them in `docs/RESULTS.md` and then mark the phase DONE. Never claim a real-device result you did not get from me.
8. **Ask before assuming** anything about the server, hosting, my devices or the existing code. If this spec looks wrong or risky, say so (especially whether iroh is the right choice once you have read the code).
9. **Everything must be free** (section 2). If something would cost money, tell me and propose a free alternative.
10. **Never log** message text, keys, tokens or full address information.
11. **Be honest about unknowns.** Verify library APIs against the docs of the exact pinned version. Do not guess an API from memory.

---

## 1. CONTEXT

LanChatShare (github.com/rudraprajapati0210/LanChatShare) is an Android messenger for local chat and resumable file sharing over Wi-Fi or hotspot, with Bluetooth pairing. Read the repo before changing anything (Phase 1). If the repo differs from the assumptions in this spec, tell me.

I am adding a **Public mode**: two people on different networks find each other by unique username, send and accept a connection request, then chat and share files directly peer to peer. No VPN app, no Tailscale or similar.

**File transfer speed is the top priority.** That is why Phases 1 to 6 only prove fast remote file transfer, before any accounts or server work.

A separate directory server (accounts, search, requests, presence; it never carries chat or files) is built in another repo. Section 9 summarizes its API so you do not need that repo.

---

## 2. HARD CONSTRAINTS

- Completely free: open-source libraries and free services only. No paid services. No Firebase unless I approve it.
- No dependency on Tailscale, Headscale or any VPN app. **No VpnService.**
- Remote transport: embed **iroh** (QUIC, hole punching, relay fallback). Pin the version and read the docs for that exact version, because the API changes between releases. Prefer the official Kotlin bindings if they are stable; otherwise evaluate the community Kotlin binding; if neither works, tell me and propose a Rust JNI bridge BEFORE building it.
- iroh's free public relays are rate-limited and recommended for development and testing. Use them first, keep the relay URL configurable so I can self-host one later, and show in the UI whether a connection is Direct or Relayed.
- iroh's default address lookup uses services run by its maintainers. Document this dependency and make it configurable.
- If you think iroh is wrong for this app after reading the code, say so and propose an alternative (for example a custom WireGuard/boringtun design) with its costs.

---

## 3. ARCHITECTURE

- Introduce a **transport interface** so LAN and Public share the same chat and file logic: `connect(peer)`, `openChatStream()`, `openFileStreams(n)`, `pathInfo()` (Direct or Relayed, RTT), `close()`.
  - `LanTransport` wraps today's code and must behave exactly as before.
  - `IrohTransport` implements the same interface.
- Clean separation: identity and keys, server client, contacts store, transport, chat protocol, file-transfer engine, UI.
- The server base URL is configurable (a build default plus a hidden debug setting) because the public hostname may change while I test.
- Store contacts, pinned keys and queued messages in the repo's existing local database.

---

## 4. UX

1. **First launch:** ask for a username. Check availability live against the server (debounce about 400 ms) with clear messages for invalid, reserved and taken names, and suggested alternatives. Offer **"Skip, use LAN only"** with a local display name (no server contact); the user can claim a public username later in settings.
2. **Two top-level sections: LAN and Public.** LAN never contacts the server and works as today.
3. **Public has four parts:**
   - **Contacts:** name, online/offline, Direct or Relayed badge while connected.
   - **Requests:** incoming (Accept, Decline, Block) and outgoing (Cancel).
   - **Search:** username prefix, minimum 2 characters, relationship state, "Send request" button.
   - **Profile:** username, discoverable toggle, hide-online-status toggle, blocked users, safety numbers, key backup export, delete account.
4. **Accepting a request:** both devices pin each other's public keys (trust on first use) and show a safety number with a "Verify" action.
5. **Decline is silent** for the sender (they see "pending" until it expires).
6. **Key changed:** block connections to that contact and show a clear warning with the new safety number.
7. **Honest status text:** Public mode uses the phone's internet (mobile data costs apply) and Relayed connections are slower.
8. Handle offline, server-unreachable, rate-limited and expired-request states with clear messages.

---

## 5. IDENTITY AND KEYS

- Generate an **account Ed25519 key** on first run. Android Keystore supports Ed25519 only on newer Android versions, so generate the key with a vetted library (for example Tink or BouncyCastle) and store the private key encrypted with a Keystore-held AES key. Check the repo's min SDK and tell me what you chose.
- Create or hold the **iroh endpoint key** and sign the binding `LCS1-BIND\n` + base64url(endpoint_id) with the account key for the server.
- **Key backup:** export an encrypted backup (password-derived key, Argon2id or scrypt) so a lost phone does not mean a lost username. Import must work on a fresh install.
- **Signing server requests:** headers `X-LCS-Key` (base64url account public key), `X-LCS-Timestamp` (Unix seconds), `X-LCS-Nonce` (base64url, 16 random bytes), `X-LCS-Signature` (base64url Ed25519 signature) over this exact string, lines separated by `\n`, no trailing newline:

```
LCS1
{HTTP_METHOD}
{PATH_AND_QUERY_AS_SENT}
{TIMESTAMP}
{NONCE}
{base64url(SHA256(request_body_bytes))}
```

  The server publishes `signing-vectors.json`; add a unit test that reproduces every vector as soon as the file exists.
- **Clock skew:** call `GET /v1/time` and keep an offset so signed timestamps stay within the server's 60-second window even if the phone clock is wrong.
- **Safety number:** SHA-512 over the two account public keys sorted bytewise; take the first 60 bytes; turn each 5-byte group into a big-endian integer modulo 100000, zero-padded to 5 digits; that gives 12 groups of 5 digits. Show digits and a QR code. Both phones must show the same number.

---

## 6. CONNECTION FLOW (Public mode)

1. Open a contact.
2. Fetch the contact's presence from the server (`GET /v1/contacts/{username}/presence`).
3. Connect with iroh using the returned address info.
4. **Verify** the remote endpoint id equals the one pinned for that contact. If not, abort.
5. Open the control stream (hello), then the chat stream, then file streams as needed.

Publish my own presence (`PUT /v1/presence`) about every 60 seconds while the app is in the foreground, and immediately when my network changes. Keep the server WebSocket open while the app is visible; treat events as hints and re-sync from REST after every reconnect. When the app is closed, poll with WorkManager (about every 15 minutes) for new requests and show a notification.

If the server is unreachable, fall back to iroh's own address lookup using only the pinned endpoint id of an existing contact.

If a contact is offline, queue messages locally and send them when they come online.

---

## 7. WIRE PROTOCOL OVER IROH

ALPN: `lanchatshare/1`.

- **Control stream** (first bidirectional stream, stays open): length-prefixed JSON frames (4-byte big-endian length, then UTF-8 JSON). First frame is `hello` with `{proto: 1, app_version, capabilities[], username}`. Reject unknown major versions politely.
- **Chat stream** (bidirectional): length-prefixed JSON `{id, type: "text", ts, body}` plus `{type: "ack", id}`. Chat never shares a stream with file data, so a large file cannot delay messages.
- **File transfer** (section 8) uses its own streams.
- Keep framing in one small module with unit tests so both phones always agree.

---

## 8. FILE TRANSFER (THE PRIORITY)

Reuse the repo's existing manifest, hashing and resume logic where it makes sense, but carry it over QUIC streams. Do NOT add a second TLS layer on the remote path (QUIC already encrypts everything).

Protocol:

1. Sender opens a bidirectional **transfer-control** stream and sends `offer {transfer_id, name, size, chunk_size, total_chunks, file_hash_algo, file_hash (if known up front)}`.
2. Receiver replies `accept {have_bitmap}` (chunks it already has, which gives resume) or `reject {reason}`.
3. Sender opens **N unidirectional data streams** and feeds each from a shared queue of missing chunks. Each chunk is `header {transfer_id, chunk_index, length, chunk_hash}` followed by the bytes.
4. Receiver verifies each chunk hash, writes the chunk at its offset, and periodically sends `progress {bitmap}` on the control stream and persists the bitmap to disk.
5. When every chunk is present, receiver verifies the whole-file hash and sends `done {ok}`.

Performance rules:

- Chunk size about 2 MiB (tunable). Start with 4 data streams; try 1, 2, 4 and 8 and keep what the benchmark shows. **QUIC uses one congestion controller per connection, so more streams do not raise the link speed by themselves.** Their benefit is keeping the pipeline full and overlapping disk, hashing and network work. Do not assume more streams are faster: measure.
- Receiver writes with positional writes into a **preallocated file** (for example `FileChannel.write(buffer, position)`), no per-chunk `fsync`, reused byte buffers, and backpressure so memory stays bounded.
- Hash while streaming (use the hash the repo already uses; hardware-accelerated SHA-256 if that is what it is).
- Scoped storage: write to an app-owned temporary file and move or copy it to the final location at the end. Ask me where final files should go.
- Run transfers in a **foreground service** with a notification and a wake lock. Check the Android 14 and 15 rules for foreground service types, including time limits on `dataSync` services, and evaluate the user-initiated data transfer job API. Tell me what you find.
- On a network switch (Wi-Fi to mobile data, airplane-mode toggle), reconnect and resume from the bitmap. Check the iroh docs for how to notify the endpoint of network changes in the pinned version.
- Debug screen: path type, RTT, throughput over time, chunk and stream stats, and a benchmark mode with adjustable chunk size and stream count.

---

## 9. SERVER API SUMMARY (so you do not need the server repo)

All bodies are JSON. Errors look like `{"error":{"code":"...","message":"..."}}`. "Signed" means the headers from section 5. `429` carries `Retry-After`. A `clock_skew` error means: refresh the time offset and retry once.

| Method and path | Signed | Purpose |
|---|---|---|
| GET `/healthz` | no | liveness |
| GET `/v1/time` | no | `{"unix_ms": ...}` |
| GET `/v1/usernames/{name}/available` | no | `{"available": bool, "reason": null\|"invalid"\|"reserved"\|"taken"}` |
| POST `/v1/accounts` | yes (new key allowed) | `{username, account_pubkey, endpoint_id, binding_sig}`; errors `username_invalid`, `username_reserved`, `username_taken`, `key_already_registered`, `rate_limited` |
| GET / PATCH / DELETE `/v1/me` | yes | own account; PATCH `{discoverable?, hide_presence?}` |
| POST `/v1/me/rotate-key` | yes (old key) | key rotation (not needed in the first version) |
| GET `/v1/users/search?q=&limit=&cursor=` | yes | `{results:[{username, key_fingerprint, relation}], next_cursor}`; relation is `none`, `pending_out`, `pending_in` or `contact` |
| POST `/v1/requests` | yes | `{to_username}`; errors `cannot_request_self`, `already_contact`, `already_pending`, `incoming_pending` (returns that request id so the UI can offer Accept) |
| GET `/v1/requests?direction=in\|out&status=pending` | yes | list |
| POST `/v1/requests/{id}/accept` | yes | returns `{contact:{username, account_pubkey, endpoint_id, key_version}}` |
| POST `/v1/requests/{id}/decline` | yes | 204, silent for the sender |
| DELETE `/v1/requests/{id}` | yes | cancel (sender) |
| GET `/v1/contacts` | yes | `[{username, account_pubkey, endpoint_id, key_version, since}]` |
| DELETE `/v1/contacts/{username}` | yes | remove for both sides |
| POST / GET `/v1/blocks`, DELETE `/v1/blocks/{username}` | yes | blocking |
| PUT `/v1/presence` | yes | `{endpoint_addr, ttl_seconds}` (opaque JSON of at most 2 KB, ttl default 120) |
| GET `/v1/contacts/{username}/presence` | yes | `{online, endpoint_addr, updated_at}` |
| POST `/v1/reports` | yes | `{username, reason}` |
| WS `/v1/ws` | first message | auth message, then events: `request.incoming`, `request.accepted`, `contact.removed`, `contact.key_changed`, `presence.updated` |

`key_fingerprint` is the lowercase hex of the first 8 bytes of SHA-256(account_pubkey).

Define a `DirectoryClient` interface with a **fake in-memory implementation** that follows this table, so the app can be built and tested before the real server exists. Use the real HTTP client when the server URL is available.

---

## 10. PRIVACY AND SAFETY

- Never log message text, keys, tokens or full address information.
- Ask for permissions only when needed (camera for QR, notifications; Bluetooth is already used by LAN).
- Blocking removes the contact, rejects their future requests and hides me from their search (the server enforces this).
- Deleting an account clears local keys and contacts after a confirmation.

---

## 11. TESTS AND REAL-DEVICE MATRIX

Unit tests: request signing against the server vectors, safety number (known inputs and outputs), key pinning and key-change handling, frame encoding, chunk scheduling and resume bitmap, username validation.

Real-device matrix (record results in `docs/RESULTS.md`, using a 1 GB test file):

| Case | Record |
|---|---|
| Same Wi-Fi | path type, average and peak MB/s |
| Wi-Fi to mobile data | path type, average and peak MB/s |
| Both on mobile data | path type, average and peak MB/s |
| Airplane-mode toggle mid-transfer | resumed correctly? |
| Kill and restart the app mid-transfer | resumed correctly? |
| Stream count 1, 2, 4, 8 | MB/s for each |
| Relayed versus direct | MB/s difference |

For each slow case, name the bottleneck you found (network, relay, disk, hashing or CPU).

---

## 12. THE 14 PHASES

Every phase ends with: tests pass, committed, PROGRESS LOG updated, and (where noted) my real-device test done. Status words in the log: `NOT STARTED`, `IN PROGRESS`, `BUILT, AWAITING MY TEST`, `DONE`.

### PART 1: Remote file transfer test (no server, no accounts)

**Phase 1: Read the repo and plan.** Depends on: nothing.
- Read the repo. Write `docs/ARCHITECTURE.md` describing the current transport, pairing, identity keys, chat protocol and resumable file transfer.
- Propose the transport interface from section 3 and list which files would change.
- Say whether iroh looks like the right choice, and which Kotlin binding you recommend after checking the current state of the official and community options.
- No code changes.
- Done when: the document exists and I have approved it.

**Phase 2: iroh connect.** Depends on: Phase 1.
- Add the pinned iroh dependency.
- Build a debug screen "Remote Test": show my connection code (iroh address info) as text and QR; paste or scan the peer's code; Connect button; show Direct or Relayed and RTT, updating live.
- Keep the relay URL configurable.
- My test: install on two phones on different networks (one on mobile data), connect, and report the path type.
- Done when: two phones on different networks connect and show their path type.

**Phase 3: One-stream file transfer with verify and resume.** Depends on: Phase 2.
- Send one file over a single QUIC stream using the existing manifest and hashing.
- Receiver writes to a temporary file, verifies the hash, and resumes after the app is killed.
- My test: send a 1 GB file, kill the receiver mid-transfer, resume, and confirm the hash matches.
- Done when: the 1 GB file arrives verified and resumes correctly.

**Phase 4: Parallel chunks and benchmark.** Depends on: Phase 3.
- Implement section 8 fully: parallel data streams, preallocated receive file, resume bitmap, backpressure, benchmark controls.
- Provide a benchmark screen and a script for me to run the section 11 matrix.
- My test: run the matrix and paste the numbers; you record them in `docs/RESULTS.md`.
- Done when: the results table exists with real measurements.

**Phase 5: Foreground service and network changes.** Depends on: Phase 4.
- Move transfers into a foreground service (check the Android 14 and 15 rules in section 8) and make transfers survive Wi-Fi to mobile data switches and airplane-mode toggles.
- My test: switch networks mid-transfer and confirm it completes verified.
- Done when: a transfer survives a network switch and completes verified.

**Phase 6: Checkpoint. STOP HERE.** Depends on: Phase 5.
- Summarize the results, the biggest bottleneck, and whether iroh meets the speed goal.
- Recommend whether to continue to Part 2 or change approach.
- Do not start Phase 7 until I say so.
- Done when: I have read the summary and told you to continue.

### PART 2: Public mode (needs the server, or the fake client until it exists)

**Phase 7: Identity, keys and server client.** Depends on: Phase 6 (and my go-ahead).
- Account key generation and encrypted storage, iroh endpoint binding, request signing, clock-offset handling.
- The `DirectoryClient` interface (section 9) with the fake implementation and the real HTTP client, and a configurable server URL.
- If `signing-vectors.json` exists, ask me to paste or add it and test against it.
- Done when: signing tests pass (including every server vector, if available).

**Phase 8: First launch and the LAN/Public shell.** Depends on: Phase 7.
- Username screen with live availability, "Skip, use LAN only", the two top-level sections with LAN unchanged, and an empty Public section.
- Done when: I can claim a username against the fake client and LAN mode still works.

**Phase 9: Search, requests and contacts UI.** Depends on: Phase 8.
- Search, outgoing and incoming requests (accept, silent decline, cancel, block), contacts list, all wired to the `DirectoryClient`, with proper error and empty states.
- Done when: the full request flow works against the fake client and, if the server is ready, against the real server.

**Phase 10: Key pinning and safety numbers.** Depends on: Phase 9.
- Pin keys on accept; show the safety number as digits and QR with a "Verify" action; handle `contact.key_changed` by blocking and warning.
- My test: two phones show the same safety number.
- Done when: both phones show the same number and a changed key is blocked in a test.

**Phase 11: Presence and connect through the server.** Depends on: Phase 10 and a running server (ask me).
- Publish presence, subscribe to the WebSocket, fetch a contact's presence, connect with iroh, verify the endpoint id against the pinned key, fall back to iroh address lookup when the server is down.
- My test: two accounts on different networks connect from the contacts screen.
- Done when: that test works.

**Phase 12: Chat over iroh.** Depends on: Phase 11.
- Control and chat streams, acks, an offline queue with retry, the Direct or Relayed badge.
- Done when: messages flow both ways and queued messages are delivered when the peer comes online.

**Phase 13: File transfer inside contacts.** Depends on: Phase 12.
- Hook the transfer engine from Part 1 into contact chats, with progress, cancel, resume, notifications, and WorkManager polling for new requests when the app is closed.
- My test: send a 1 GB file from one account to another and resume after a network switch.
- Done when: that test works.

**Phase 14: Polish and final checks.** Depends on: Phase 13.
- Profile settings (discoverable, hide online status, blocked list, delete account), key backup export and import, a final pass over every error state, the full matrix again, and a list of what could not be verified.
- Done when: the matrix is complete and the PROGRESS LOG lists open problems.

---

## PROGRESS LOG (the agent edits ONLY this section; keep it short and accurate)

```
Last updated: 2026-11-29, Phase 3, background lifecycle fix built in APK 0.3.2

Phase status:
 1  Read repo and plan ........................ DONE
 2  iroh connect .............................. DONE
 3  One-stream transfer ....................... BUILT, AWAITING MY TEST
 4  Parallel chunks and benchmark ............. NOT STARTED
 5  Foreground service and network changes .... NOT STARTED
 6  Checkpoint (stop for my decision) ......... NOT STARTED
 7  Identity, keys, server client ............. NOT STARTED
 8  First launch and LAN/Public shell ......... NOT STARTED
 9  Search, requests, contacts UI ............. NOT STARTED
10  Key pinning and safety numbers ............ NOT STARTED
11  Presence and connect through server ....... NOT STARTED
12  Chat over iroh ............................ NOT STARTED
13  File transfer inside contacts ............. NOT STARTED
14  Polish and final checks ................... NOT STARTED

Current phase sub-steps (tick as you go):
 [x] Record Phase 2 cross-network connection and path/RTT screenshots
 [x] Send one file over a single QUIC stream using a manifest and SHA-256
 [x] Persist receiver partial file and resume offset after process death
 [x] Build debug/release APKs and pass automated protocol checks
 [x] Move remote link to a foreground service and retain it through navigation, Home and lock
 [x] Persist sender file and peer code; retry from receiver offset after reconnection
 [ ] Verify background progress and automatic resume on two real phones
 [ ] Confirm 1 GB kill-and-resume on two real phones

Handoff note (what to do next, uncommitted work, anything I must know):
 Phase 2 owner screenshots on 2026-11-29 show Direct on mobile data (152 ms) and Wi-Fi (16 ms); see docs/RESULTS.md. Owner found APK 0.3.1 drops the connection and transfer when navigating away and does not resume. APK 0.3.2 moves the endpoint into a user-started foreground service, persists endpoint identity, peer ticket and sender file, and retries the saved offer. Twenty-four unit tests and debug/release builds pass. A one-emulator probe kept the endpoint service through Appearance, Home and lock and confirmed it starts again after force-stop and reopening; two-emulator transfer probing was limited by host memory and Android UI stalls. The two-phone background transfer and 1 GB kill-and-resume result remain owed before Phase 4. Uncommitted work: none after checkpoint commit.

Decisions made (iroh version, binding used, hash algorithm, storage location, min SDK):
 Owner approved Phase 1 architecture on 2026-11-28. Official iroh Android AAR 1.2.0 pinned; min SDK 30; current LAN uses P-256 and SHA-256. Remote Test now uses Android's connectedDevice foreground-service type for a phone-to-phone network session; Android's dataSync type has a six-hour background quota on Android 15+. The debug endpoint key and outgoing payload are app-private and excluded from backup. Final external storage not decided.

Open problems:
 Free iroh Community relays are rate-limited with no uptime guarantee; production free-service capacity remains unproven. Relay fallback and path changes were not exercised by the screenshots. APK 0.3.2 background transfer and automatic resume have not been run on real phones. Two concurrent API 37 emulators exhausted host memory, preventing an end-to-end emulator transfer. On this Windows host, Gradle test workers need a process with quotes removed from PATH and --no-daemon.

Latest measured speeds (full table in docs/RESULTS.md):
 Phase 2 connection only: mobile data Direct 152 ms RTT; Wi-Fi Direct 16 ms RTT. No throughput measured.

Server status (URL, ready or not):
 (unknown, ask the owner)
```
