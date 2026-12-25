<h1 align="center">
  <img src="assets/logo.svg" alt="WrtPulse logo" width="160">
  <br>
  WrtPulse
</h1>

<p align="center">
  <strong>An Android app for managing OpenWrt routers over SSH.</strong>
</p>

<p align="center">
  <a href="https://github.com/iamvivekkaushik/WrtPulse/stargazers"><img src="https://img.shields.io/github/stars/iamvivekkaushik/WrtPulse?style=flat-square" alt="GitHub stars"></a>
  <a href="https://github.com/iamvivekkaushik/WrtPulse/releases/latest"><img src="https://img.shields.io/github/v/release/iamvivekkaushik/WrtPulse?style=flat-square" alt="Release"></a>
  <a href="LICENSE.md"><img src="https://img.shields.io/github/license/iamvivekkaushik/WrtPulse?style=flat-square" alt="License"></a>
  <a href="https://play.google.com/store/apps/details?id=com.vivekkaushik.wrtpulse"><img src="https://img.shields.io/badge/Google_Play-install-414141?style=flat-square&logo=googleplay&logoColor=white" alt="Install from Google Play"></a>
  <img src="https://img.shields.io/badge/Android-9%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android 9+">
  <img src="https://img.shields.io/badge/OpenWrt-21.02%2B-00B5E2?style=flat-square&logo=openwrt&logoColor=white" alt="OpenWrt 21.02+">
</p>

<p align="center">
  Wi-Fi, clients, WAN, firewall and firmware from your phone.<br>
  See every command before it runs.<br>
  Free, MIT-licensed, no ads, no account, no analytics.
</p>

<p align="center">
  <a href="#install">Install</a> &middot;
  <a href="#requirements">Requirements</a> &middot;
  <a href="#what-it-does">Features</a> &middot;
  <a href="#security">Security</a> &middot;
  <a href="#building">Build from Source</a>
</p>

---

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/02_dashboard.png" alt="Dashboard: uptime, load, CPU, RAM, live WAN throughput and Wi-Fi networks" width="32%">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/01_commands.png" alt="Review changes: the uci commands shown before they are applied" width="32%">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/04_zones.png" alt="Firewall zones: allow or block forwarding between zones" width="32%">
</p>

No agent is installed on the router, no cloud service sits in the middle, and nothing is
scraped out of LuCI. The app opens an SSH session to the router and runs the same commands
you would type yourself — `ubus`, `uci`, `iwinfo`, `logread`, `apk`/`opkg`, `sysupgrade` —
then parses the output. If the router can do it from a shell, the app can do it; if it
cannot, the app does not pretend otherwise.

## Install

**Get it on Google Play:** <https://play.google.com/store/apps/details?id=com.vivekkaushik.wrtpulse>
— or take the APK from the latest [GitHub Release](../../releases/latest).

## Requirements

- **Phone** — Android 9 or newer.
- **Router** — OpenWrt with SSH enabled; 21.02 or newer recommended. LuCI does not have to be
  installed. Packages are handled with `apk` on 25.12 and newer and with `opkg` before it.

## What it does

| | |
|---|---|
| **Dashboard** | CPU, RAM, flash, load, uptime and live throughput, one batched command per second. The upstream card follows whichever interface actually holds the default route, so it is right whether the WAN is a cable or a Wi-Fi client. Reboot and a speed test live here. |
| **Clients** | Every device on the router, wireless and wired, with signal, lease, and per-client usage when `nlbwmon` is installed. Rename, block, wake-on-LAN, and DHCP reservations. **Pause** a device's internet for 15 minutes, an hour, until 07:00 or a time you type: the end is written into the firewall rule itself (fw4's `stop_date`), so the router lifts it on time with the phone off, and the row counts down from the rule it reads back. Needs fw4 (OpenWrt 22.03 or newer). |
| **Network** | **LAN & local network** — the subnet, the DHCP server on it, static leases, and the switch VLANs behind it. **Internet & WAN gateways** — the uplinks, their port and VLAN tag, the IPv4 protocol, IPv6 and prefix delegation, and a connection test. Radios and wireless interfaces. Add or edit APs and station (client) links, change channel, width, encryption and SSID. Every change is staged, shown as a diff, and applied in one `uci batch`. Neighbour scans suggest the least busy channel. **Mesh** — seamless hand-off across your SSIDs and your other OpenWrt routers as nodes, wired or over 802.11s. |
| **Terminal** | A real SSH shell with a VT screen model — cursor addressing, scrollback, selection and paste — and multiple tabs on one connection. |
| **System** | Live logs (`logread -f`), packages, services, **LEDs** — every LED the router exposes with the modes its triggers allow, the colours the LEDs behind one lens can make together, and a connectivity watch (white / yellow / red, or whatever the lens can show) installed as a procd service — firmware, backup & restore, regulatory domain, and SSH keys. |

### LAN & local network, in more detail

- **Subnet** — the router's own address and netmask, with the live address, broadcast and
  bridge MAC beside them. Configs that spell the address as `ipaddr '192.168.1.1/24'` are read
  and written back the same way, because those carry no `netmask` option to write to.
- **DHCP server** — on or off, the pool drawn across the subnet as a band, start offset, max
  leases, lease time, and the raw `dhcp_option` list.
- **Leases** — every device the router can see, whether it took a lease or only turned up in
  the neighbour table, and the static leases as their own list. Reserve the address a device
  already holds from its row, or add one by hand; edit and delete by swipe.
- **VLANs** — the port matrix, on both switch models. DSA boards get their `bridge-vlan`
  sections with the sockets by name; swconfig boards get the chip's own port numbers, its
  per-port link state (the only place that exists, since those sockets are not netdevs) and
  which port is the CPU, read from `swconfig dev X help`. Tapping a port cycles it untagged →
  tagged → off. The refusals are the ones that would take the board off the network with
  nothing left to fix it from: a VLAN with no CPU port, an untagged CPU port across two VLANs,
  a socket untagged in two VLANs, and anything that strands the VLAN the LAN itself rides.

Everything is staged and applied in one pass across both `network` and `dhcp`, because a
subnet that moves without its DHCP pool leaves every client asking the wrong router for an
address. The one change that ends the session issuing it — moving the router's own address —
is allowed, and says so before the fact: the connection dies with the reload, the phone keeps
a lease on the old subnet until it renews, the saved router entry follows the router to its
new address, and that address is a first contact for host keys.

### Mesh, in more detail

- **Hand-off** — 802.11r fast transition and 802.11k/v steering on every SSID the LAN carries,
  with the mobility domain derived the way hostapd derives its own default, so a node set up by
  hand still agrees. Open and WPA1-mixed SSIDs get steering only and say why.
- **Nodes** — any other saved OpenWrt router becomes a node of the one in hand: the classic
  dumb AP (static address below the primary's DHCP pool, gateway and DNS pointed at the primary,
  DHCP, DNS and firewall off, the WAN socket folded into the LAN on DSA, swconfig and
  separate-netdev boards alike) carrying the primary's SSIDs with hand-off. The join runs on
  the node while the app is connected to it, from a profile the primary's Mesh page sealed into
  its saved row — a fresh box rejects SSH on its WAN side, so it cannot be reached the other way.
- **Wireless backhaul** — an 802.11s point on the primary's 5 GHz radio, pinned to a fixed
  non-DFS channel, that wireless nodes join and relay for each other. The stock `wpad-basic-*`
  cannot do 802.11s; the page swaps in `wpad-mesh-*` (one apk transaction, or a download-first
  opkg sequence that keeps the old build if the new one will not install) and waits for the
  radios to come back.
- **Nothing to chase** — the app installs its key first, saves a backup to the phone, writes
  the node in one batch under a 180-second rollback the node enforces itself, then finds the
  node at its new address once the phone has hopped to the home Wi-Fi and confirms. Only
  after that do the services go off. Leave mesh restores the backup and reboots.

### Internet & WAN gateways, in more detail

- **The uplinks** — every interface the firewall treats as a WAN, plus anything actually
  carrying a default route, so a router uplinked over Wi-Fi is listed without being called
  "wan". Lowest route metric first, which is how the kernel decides. Public address, delegated
  IPv6 prefix, live throughput and uptime for whichever one is selected.
- **Connection test** — pings the gateway, two public resolvers and a name, because "the line
  is down" and "DNS is broken" look identical from a browser and different from here.
- **Port, VLAN, MAC, MTU** — the socket the ISP is plugged into, an 802.1q tag written as a
  real `config device` the interface then names, a cloned MAC, and the MTU. An uplink that is
  a radio says so instead of offering ports it does not have.
- **IPv4 protocol** — DHCP, static and PPPoE in full. Every other protocol is listed with
  whether this router can actually run it, read from `/lib/netifd/proto`, and named with the
  package that would provide it — but not edited, because an interface set to a protocol whose
  settings are blank never comes up.
- **IPv6** — off, native DHCPv6, dual-stack over an existing PPPoE session, or relay, plus the
  prefix length asked of the ISP and how the LAN addresses itself. Relay writes both halves:
  the LAN relays, and the upstream is marked master so odhcpd knows what it is relaying from.
- **Failover order** — every uplink's route metric on one card. Lower wins the default route;
  the rest carry traffic only once the winner's route is gone. That is the whole of failover on
  a router without mwan3, and the review sheet says so rather than implying a health check.

Applying arms a rollback first. The router copies `/etc/config/network`, starts a detached
watcher, and puts the copy back unless the app reaches it again within 30 seconds — and what
counts as reaching it is the app having re-read the config, not `ifup` returning 0, because
ifup answers long before a PPPoE session is up. Adding a second uplink is not here yet:
failover between two WANs is route metric, which the screen shows, or mwan3, which the app
does not configure.

### System, in more detail

- **Packages** — the installed list, available updates, and feed search, on both `apk` (25.12+)
  and `opkg`. Installs and removals run the package manager's own dry run first and show what
  it said. A short list of packages the router needs in order to boot, or to stay reachable,
  has no Remove button at all.
- **Services** — every init script, with whether it is running, whether it starts at boot, and
  its PID. Start, stop, restart, reload, enable, disable — each showing the exact command
  before it runs.
- **Firmware** — attended sysupgrade through `owut`, five gates on one screen, each carrying
  its own state: back up the config to the phone; ask the upgrade server, whose answer is shown
  as it came (server, target, version, its own verdict quoted) along with the packages a plain
  flash would lose, by name; build and download — streamed, so there is a real progress bar —
  or fetch a URL, or push a `.bin` from the phone; let `sysupgrade -T` check it. Gate five stays
  locked until the four above it are green, then opens a red-zone screen of its own where the
  consequences get the whole display and a three-second hold is the only way past them. After
  the flash a watch screen retries the connection every ten seconds, logs each attempt, re-reads
  the version and says outright in red if it did not change, and offers to put the named
  packages back.
- **Backup & restore** — `sysupgrade -b` pulled onto the phone, kept in app-private storage,
  shared or saved from there; every archive on the phone is listed with the hostname inside it,
  and ones from another router are marked. The paths a backup carries beyond `/etc/config` are
  editable in place (`/etc/sysupgrade.conf`), and a switch takes a snapshot before every Apply
  on the Network screens, keeping the last five. Restore goes the other way through three
  gates drawn as a checklist: the phone reads the archive (a real tar reader — it refuses
  anything that is not an OpenWrt config or that climbs out of `/`), the router hashes what
  arrived, and the router's own `tar -t` lists it. The current config is saved to the phone
  first, and only then is `sysupgrade -r` offered, behind a three-second hold, with the reboot
  after it. Archives from another router are flagged by hostname and LAN address before the hold.
- **Country** — the Wi-Fi regulatory domain, set across every radio at once.
- **SSH keys** — the router's `authorized_keys` with SHA256 fingerprints, marking the entry the
  app itself is signed in with.

## How it decides what to do

Four rules run through the codebase, and most of the odd-looking decisions follow from them.

**Show the command.** Every write names the shell it is about to run, before it runs. This is
why [`ops/Commands.kt`](app/src/main/java/com/vivekkaushik/wrtpulse/ops/Commands.kt) holds every
command in the app rather than scattering strings through the UI.

**Dry run first.** Where the router offers one — `apk add --simulate`, `opkg --noaction`,
`sysupgrade -T`, a `uci` diff — the app runs it and shows the answer instead of inventing its
own prediction.

**Refuse from a list row what cannot be undone.** Nothing on the router knows that one line in
`authorized_keys` is how your phone gets in, or that stopping `dropbear` kills the command
doing the stopping. The app knows, so it does not offer those from a row. A user who means it
has a terminal two tabs away.

**Trust the router over the app.** An exit code of 0 is not proof the thing happened —
`/etc/init.d/cron start` returns 0 on a router with no crontabs and starts nothing. State is
re-read after every write, and the screen reports what the router says, not what the command
claimed.

## Architecture

```
net/    SSH transport — connection, host keys, key generation, Keystore sealing
ops/    Commands the router runs, and the parsers for what comes back. No Android types.
data/   One store per screen: state, the writes it allows, and the guards on them
ui/     Compose screens and the shared component set
db/     Room — saved routers and local client names
```

`ops/` is deliberately free of Android dependencies, which is what makes the parsers testable
on the JVM. The stores in `data/` hold Compose state and own every command their screen can
issue, including the refusals — `ServiceStore.actionBlock`, `PackageStore.removalBlock`,
`FirmwareStore.flashBlock`, `SshKeyStore.removalBlock` are all the same idea.

## Security

- Passwords and private keys are sealed with an Android Keystore key and stored in Room, never
  in plaintext or in shared preferences.
- The first unseal of each launch is gated behind the device screen lock. If the device has no
  lock configured there is nothing to gate with, and the app says so rather than pretending.
- Host keys are trust-on-first-use: the app reads the key and hangs up **before** authenticating,
  so nothing secret is sent to a router it does not recognise. A changed key stops the
  connection and shows both fingerprints.
- The app can generate its own ed25519 key, install it, and prove it works with a fresh
  key-authenticated connection before the password is discarded.
- Config backups pulled off the router contain its private host keys. They are written to
  app-private storage and only leave through a share sheet you tap.

## Building

Needs a JDK 17+ — the one bundled with Android Studio works:

```bash
JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home" ./gradlew assembleDebug
```

Run the unit tests:

```bash
./gradlew testDebugUnitTest
```

770 JVM tests, mostly over `ops/` — real command output captured from a router, parsed and
pinned. Where an outside authority exists it is used: key fingerprints are checked against
`ssh-keygen -lf` rather than against the app's own maths.

Kotlin 2.2.10 · AGP 9.4.0 · Compose BOM 2026.02.01 · Room 2.8.4 · minSdk 28 · targetSdk 36.
SSH is JSch with BouncyCastle, which Android needs for ed25519.

## Translations

The app ships in English, German, Spanish, Brazilian Portuguese, Russian, Simplified Chinese, Indonesian and Italian, and follows the phone's
language (or, on Android 13 and later, its own setting under Settings › Apps › WrtPulse ›
Language). Every word it writes is a string resource; [TRANSLATING.md](TRANSLATING.md) covers adding a language, the rules for
translators, and the Weblate setup.

## Releasing

Builds, tests and releases go through fastlane, and GitHub Actions calls the same lanes, so
what CI runs is exactly what runs on a workstation. Needs Ruby 3.1+ (macOS's system Ruby is
too old — `brew install ruby` or rbenv), then:

```bash
bundle install
bundle exec fastlane android check      # unit tests + lint — what CI gates on
bundle exec fastlane android debug      # debug APK
bundle exec fastlane android release    # signed AAB + APK
```

`release` signs with the upload keystore, read from the environment or from an untracked
`keystore.properties` in the repo root:

```properties
KEYSTORE_FILE=/absolute/path/to/release.jks
KEYSTORE_PASSWORD=…
KEY_ALIAS=…
KEY_PASSWORD=…
```

With none of these set the release build is unsigned and the lane refuses — it never quietly
produces something that cannot ship. `VERSION_NAME` and `VERSION_CODE` in the environment
override the Gradle defaults.

**CI.** `.github/workflows/ci.yml` runs `check` and uploads a debug APK on every push and pull
request. `.github/workflows/release.yml` fires on a `v*` tag: it restores the keystore from
`KEYSTORE_BASE64` (`base64 -i release.jks`), reads `versionName` and `versionCode` from
`app/build.gradle.kts` — refusing a tag that disagrees with the name, or a code that did not move
since the previous tag — builds the signed AAB and APK, and attaches both to a GitHub Release
whose body is the release notes. If a `PLAY_JSON_KEY_BASE64` secret (the Play Console service-account JSON, base64) is present it also
uploads the AAB straight to the production track (no internal-testing stop); without it that step is skipped, so the pipeline is
useful before Play is set up. Secrets to add under Settings › Secrets and variables › Actions:
`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`,
`KEY_PASSWORD`, and optionally `PLAY_JSON_KEY_BASE64`.

**Cutting a release.** Bump `versionCode` and `versionName` in `app/build.gradle.kts`, write the
notes to `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt` (under 500 characters —
Play rejects longer; copy them to `default.txt` too, which is the fallback for any version without
its own file), commit, and tag `v<versionName>`. The one file then goes to both places: `supply`
uploads it as the Play "What's new", and the GitHub Release uses it as its body, with GitHub's
generated commit list underneath.

**Changing the Play listing without a release.** The listing text is
`fastlane/metadata/android/en-US/{title,short_description,full_description}.txt` (30, 80 and
4000 characters at most). A release carries it up, and so does the `listing` lane on its own:
Actions › Listing › Run workflow, which is `.github/workflows/listing.yml`. It starts as a dry
run — Play checks the edit and publishes nothing — and publishes once the box is unticked.
Play reviews a listing change before it shows on the store. The lane leaves the icon, feature
graphic, screenshots and release notes alone. The phone screenshots are rendered from
`fastlane/frames/` (captions in `shots.json`, masked screens, `frame.py`); see its README.

## Website & privacy policy

`site/` is the landing page and the privacy policy, published to GitHub Pages by
`.github/workflows/pages.yml` on every push that touches it — at
<https://wrtpulse.vivekkaushik.com/> and
<https://wrtpulse.vivekkaushik.com/privacy.html>, which is the URL the Play listing
needs. `robots.txt` and `sitemap.xml` sit beside them; a new page needs a line in the sitemap.
`llms.txt` states the same facts as plain text for AI assistants. Three lines carry a date by
hand and want changing together when the facts on the page change: "Answers checked on …" under
the homepage's Questions, the "Facts, checked on …" line in `llms.txt`, and the homepage's
`lastmod` in the sitemap. The store images are copied in from `fastlane/metadata/android/en-US/images` at deploy
time rather than committed twice; to preview locally, run the same copy:

```bash
mkdir -p site/assets && cp fastlane/metadata/android/en-US/images/{icon,featureGraphic}.png fastlane/metadata/android/en-US/images/phoneScreenshots/*.png site/assets/
```

Pages has to be set to **GitHub Actions** as its source once, under Settings › Pages.

## Not done yet

Scheduled tasks (cron) is not built; its row on the System screen stays hidden until it does
something. On
the LAN screen the reads and the subnet move are verified against a real router — a router was
moved from 192.168.1.1 to 192.168.0.1 through it, taking the session with it as designed, and
the saved entry followed. The VLAN port matrix is built and gated but has not been applied to
live hardware, and swconfig boards are read-only by design. On the WAN screens the reads and
the connection test are verified against a real router; the editors and the rollback apply are
unit-tested but have not been run against a live uplink. The
restore has been built and gated but not yet run end to end on a live router — everything up
to and including the router's `tar -tzf` listing has. The firmware flash itself, and the reboot
watch after it, have been built and gated but not yet run end to end on a live router —
everything up to and including `sysupgrade -T` has.

The mesh join and leave are unit-tested end to end over captured configs (DSA, filtering
bridge, swconfig, separate WAN netdev) and the wpad swap was simulated against a live router,
but neither has yet been run against a second physical router.
