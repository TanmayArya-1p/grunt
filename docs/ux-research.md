# UX patterns worth stealing for *grunt* (minimal Material 3 Android)

Research on Termius, Tailscale (Android), KDE Connect (Android). App context: phone holds
WebAuthn keys in Keystore; a laptop daemon presents a virtual FIDO2 USB device and relays
CTAP2 over Tailscale. Existing screens: Devices, Keys, Activity, Settings.

---

## 1. Termius (SSH client)

| Feature | Why it is good UX | Compose/M3 effort | Fits minimal M3? |
| --- | --- | --- | --- |
| **Host key fingerprint prompt with explicit fingerprint text** ("verify this matches") shown once, then remembered | The core anti-MITM ritual. Termius shows the full fingerprint plus a *why* hint; the user only sees it once per host because it is stored | Moderate (a dialog + persisted `HostKeyRecord` + diff check on reconnect) | Yes. One dialog, shown rarely. |
| **"Host key changed" is a distinct, red state, not a normal prompt** | A changed key is an emergency (rebuild vs impersonation). Termius refuses to silently overwrite; it warns that accepting may indicate interception | Trivial once fingerprints are stored (a boolean compare) | Yes, and strongly aligned: rarity makes it loud. |
| **Per-session state dot: green = unread output, yellow = needs input, red = error/failed connection** | Solves "which of my 8 hosts is the one asking me for a password?" without opening each | Moderate (state enum per device + tiny badge in list item) | Yes, but only 3 states. Resist adding "connecting/idle/paused". |
| **Hosts grouped + tagged, with a search/filter field** | Scales from 2 to 30 hosts without a settings maze | Trivial for `filter`; moderate for grouping | Searchable list: yes. Nested user-defined groups: **no, clutter** at grunt's scale. |
| **Credential is a first-class object referenced by hosts ("Keychain"), not a password field** | Matches grunt exactly: the passkey is the credential, the laptop is where it is used. Users learn one mental model | Already the design | Yes. Keep Keys and Devices as separate top-level destinations. |
| **Post-failure diagnostic text** ("timeout" vs "refused" vs "auth denied"), not a generic "failed" | Users fix their own Tailscale/firewall problems instead of filing bugs | Trivial (map error enum to a string) | Yes. |
| **Auto-detect host OS / set host icon from handshake** | Cheap personality; makes a list of IPs scannable | Moderate (needs daemon to report `os`) | Optional; **skip if it costs daemon work.** |

## 2. Tailscale (Android)

| Feature | Why it is good UX | Compose/M3 effort | Fits minimal M3? |
| --- | --- | --- | --- |
| **8dp status dot per device row (green online / grey ring offline), colour from netmap state** | One glaceable bit of truth per row. No text needed, no layout shift | Trivial | Yes. The single best-value pattern here. |
| **Tap device -> detail screen: name, status line, addresses as copy-on-tap rows** | The list stays clean; detail holds the boring-but-needed data | Trivial (`ListItem` + `LocalClipboardManager.setText`) | Yes. Copy-on-tap with a trailing clipboard icon is idiomatic M3. |
| **Ping as a `ModalBottomSheet`, not a full screen** | The connectivity check is transient; the sheet preserves the list underneath and dismisses by swipe | Moderate (sheet + coroutine stream of results) | Yes, if the sheet shows numbers only. |
| **Ping result shows *path*, not just RTT**: direct / via peer relay / via relay region | Explains "why is it slow" without a docs page. Directly mirrors grunt's Tailscale transport (direct vs DERP) | Moderate (`tailscale ping` already reports this; grunt's daemon must forward it) | Yes. High diagnostic value, one line of text. |
| **Bounded result count: 5 replies or a 10s cutoff, then stops** | Ends the interaction for the user. No cancel button needed, no runaway loop | Trivial | Yes. |
| **Pin/favourite a device (pin icon in detail app bar)** | Keeps the one laptop at the top of a growing list | Trivial | Maybe. One pin is fine; a reorderable list is clutter. |
| **Latency line chart (Vico) in the ping sheet** | Pretty, and shows jitter/spikes at a glance | Large (third-party chart dep, axis/range tuning) | **No. Against minimal.** Print `12 ms` per reply and a min/avg. |
| **Exit node section that turns blue when active** | Ambient state for a global setting | n/a for grunt | n/a |
| **Search field with debounced filter over peers** | Needed at 30+ devices | Trivial | Skip until the device list exceeds ~8. |

## 3. KDE Connect (Android)

| Feature | Why it is good UX | Compose/M3 effort | Fits minimal M3? |
| --- | --- | --- | --- |
| **Explicit pairing state machine surfaced in UI**: NotPaired / Requested / RequestedByPeer / Paired | The user always knows whether they are *waiting on the other side* or *owed an action*. Kills "did it work?" | Moderate (sealed class + state-driven list item) | Yes. grunt's add-laptop flow is the same shape. |
| **Short timeouts (25-30s) on the pairing request, then auto-revert to NotPaired** | Prevents a permanently "Pending..." row. Failure is bounded and visible | Trivial (`withTimeout` + state reset) | Yes. Do this instead of an infinite spinner. |
| **Fingerprint comparison as the trust ritual, stored cert = trust TOFU** | Users accept once, then never re-verify. Same model Termius uses | Moderate (already needed for grunt's device identity) | Yes. |
| **"Remembered but unreachable" as a distinct, non-alarming state** | A paired device that is merely asleep should not look broken or errored | Trivial (3rd enum value) | Yes. Critical for a phone+laptop pair that is rarely both online. |
| **Ping = a notification on the far device ("Ping!")** | Confirms end-to-end reachability through the *app stack*, not just ICMP | Moderate (requires daemon cooperation) | Yes if cheap; otherwise fold into the connection log. |
| **Copy-on-tap for addresses/IDs everywhere** | The user pastes the tailnet address into the laptop's daemon config; typing it is the #1 friction | Trivial | Yes. |
| **Battery level of the peer shown in UI** | Answers "will my laptop survive this session" | Moderate (daemon must report it) | **No. Out of scope, clutter.** |
| **Persistent notification showing current connection, dismissible in settings** | Ambient trust state; grunt's approval window has the same need | Moderate (foreground service channel + toggle) | Yes as a *toggle*, default off if possible. |
| **"Send clipboard" Quick Settings tile (Android 14)** | The escape hatch Android 10+ forces on background clipboard access | Moderate (TileService) | Not applicable to grunt, but proves: **a QS tile is the M3-native way to expose one action.** |

---

## Prioritised list (value / effort)

1. **Per-device status dot in the Devices list** (green online, grey offline, amber needs-approval). One bit of truth per row; zero layout cost. *trivial*
2. **Copy-on-tap for tailnet address and device ID**, with a trailing clipboard icon on `ListItem`. Kills the worst manual-entry step. *trivial*
3. **"Remembered but unreachable" as its own state**, distinct from "never paired" and "error". Stops a sleeping laptop looking broken. *trivial*
4. **Bounded connection test: 5 attempts or 10s, auto-stops, prints per-attempt ms.** Self-terminating; no cancel button needed. *trivial→moderate*
5. **Specific failure strings** ("no route to 100.x", "daemon refused", "auth failed"), never a bare "failed". Lets users self-diagnose. *trivial*
6. **Explicit pairing/setup state machine** (Idle → Requested → AwaitingDaemon → Paired) rendered in the device row and detail header. Removes "did it work?". *moderate*
7. **Pairing/approval request auto-expires after ~30s** and reverts visibly. Prevents stuck pending rows. *trivial*
8. **Transport path in the test result** (direct vs DERP relay), with the RTT. Mirrors `tailscale ping`; explains slowness without docs. *moderate (daemon must report it)*
9. **Device detail screen holding the boring data**: name, status line, addresses, last-seen, transport, and the connection log. Keeps the list clean. *trivial*
10. **First-use fingerprint confirmation dialog with the full fingerprint and a one-line "compare with the laptop" hint**, then remember. The security ritual, shown exactly once. *moderate*
11. **Red, blocking "device identity changed" state** that refuses a silent overwrite. Clouded by rarity, so it stays loud. *trivial once 10 exists*
12. **Pinned/favourite device** so the primary laptop sorts first. *trivial*
13. **Search/filter field** on Devices and Keys, but only once either list can exceed ~8 entries. *trivial*

## Skip these (against a minimal design)

- **Latency line chart** in the ping sheet. Needs a third-party chart library and axis tuning; a number and a min/avg is strictly more useful. Real cost: a Vico-like dependency for one screen.
- **Nested, user-defined groups for devices.** Termius scales to 92 hosts; grunt has 1-3. Groups add a navigation level and an empty state for no gain. A pin plus search covers it.
- **Peer battery level.** Cute once, then permanent chrome that answers a question nobody asked in this workflow.
- **Multi-device sync/vault, team sharing, snippet libraries** from Termius. Entirely out of scope for a local passkey authenticator; adds an account system and a sync backend.
- **Colour-coded session states beyond 3.** Termius gets away with green/yellow/red because a terminal has rich states. In grunt, more than "ok / needs you / broken" is decoration.
- **Full-screen ping activity.** A `ModalBottomSheet` is the M3-correct container for a transient check; a whole destination implies more than it delivers.
- **Always-on persistent notification without a settings toggle.** Show it during the approval window only; a permanent icon in the status bar is exactly the clutter a minimal app should not have.
