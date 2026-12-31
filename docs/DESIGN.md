# AndroLinux: Design Spec

Status: draft for community review.

## 1. Goals

1. **A real Linux computer as an Android app.** No root, no replacing Android, no special phone.
2. **Offline first.** After setup, everything works with no internet.
3. **It runs everything; only the scale changes.** Anything a Linux ARM64 terminal can run should run here, including `sudo apt`, compilers, notebooks and terminal tools such as Claude Code.
4. **Bring your own hardware (BYOK).** Users who want more power rent or own it themselves and plug it in. The project runs no servers and handles no money.
5. **A computer for anyone, on any phone.** Learners, hobbyists, adults and professionals. Simple GUI, small downloads, and no limits on what the user can do: it's their computer. Digital and online safety is covered by a tutorial video, not by restrictions.

### Non-goals

- Running Linux as the phone's main OS (postmarketOS covers that).
- Offloading live desktop rendering to remote machines (network delay makes it unusable).
- Hosting compute, AI or storage for users.

---

## 2. Architecture

```
┌──────────────────────────────────────────────────────────┐
│ Android                                                  │
│ ┌──────────────────────────────────────────────────────┐ │
│ │ AndroLinux app (Kotlin)                              │ │
│ │  • GUI: launcher, setup wizard, settings, Hardware   │ │
│ │  • Session manager (foreground service)              │ │
│ │  • Display + input bridge (X11 / VNC → Android)      │ │
│ │  • Audio bridge (PulseAudio → AAudio)                │ │
│ │  • Key vault (Android Keystore, encrypted)           │ │
│ │  • Local control socket  ◄──────────────┐            │ │
│ ├─────────────────────────────────────────┼────────────┤ │
│ │ proot (bundled as lib*.so in the APK)   │            │ │
│ ├─────────────────────────────────────────┼────────────┤ │
│ │ Linux world: Debian ARM64               │            │ │
│ │  • apt, sudo, bash, normal userland     │            │ │
│ │  • hoodfit CLI ─────────────────────────┘            │ │
│ │  • hoodfit plug-ins (apt packages)                   │ │
│ └──────────────────────────────────────────────────────┘ │
└──────────────────────────────────────────────────────────┘
          │ SSH / HTTPS, only when the user plugs something in
          ▼
   User's own hardware: rented GPU, server, Jupyter kernel, storage
```

### 2.1 Linux world

- **Distribution:** Debian stable, ARM64. An armv7 (32-bit) build is an open question for older phones.
- **Execution:** proot (ptrace-based). Programs run natively on the phone's CPU, with no emulation.
- **`sudo`:** works inside proot as fake root. `apt`, `dpkg` and system packages behave normally.
- **Image:** built reproducibly with `debootstrap` in `androlinux-rootfs`, downloaded once, checksum-verified, unpacked to app-private storage.
- **App packs:** optional meta-packages that keep the base image small: `androlinux-pack-coding`, `androlinux-pack-office`, `androlinux-pack-notebooks`.

### 2.2 Android app

- **Executable restriction (Android 10+):** apps can't execute files they downloaded into their data folder. `proot` and its loader ship inside the APK as `lib*.so` files, which Android unpacks to the app's executable native-library folder.
- **Staying alive:** a foreground service with a persistent notification. The setup wizard asks to ignore battery optimization and shows phone-maker-specific instructions (Xiaomi, Oppo, Vivo, Samsung) for allowing the app to keep running.
- **Phantom process killer (Android 12+):** Android may kill an app's child processes when there are more than 32 of them or they use a lot of CPU (users see "signal 9"). On Android 14+ the fix is a switch in Developer options ("Disable child process restrictions"); on Android 12–13 it takes an adb command. The setup wizard must explain this, and the app should detect when Linux processes get killed.
- **Processors:** `arm64-v8a` for phones; `x86_64` for emulators and Intel/AMD Chromebooks. The app picks `manifest-<arch>.json` for its processor.
- **Display:** VNC first (simple); a native X11 server drawing to an Android Surface later (faster). See §2.4.
- **External screen:** with USB-C video out, show the desktop on a monitor and use the phone as touchpad and keyboard.

### 2.3 GUI

The GUI is the project's own work and the main thing that makes AndroLinux easy for people new to Linux.

- Android-native (Jetpack Compose) launcher with big icons for Linux apps.
- Setup wizard: storage check, choose app packs, battery settings, a short tutorial video (getting started, and staying safe online).
- Built-in terminal, always one tap away.
- **Hardware** screen: the GUI front end for `hoodfit` (add, test, remove, status).
- A status badge showing where things run: "This phone" or "Plugged in: <name>".


### 2.4 Desktop (built, December 2026)

**Inside Linux** (`androlinux-pack install desktop`, about 400 MB):
- `androlinux-desktop start|run|stop|status` starts TigerVNC's `Xvnc` with Xfce. The app runs
  `androlinux-desktop run WIDTHxHEIGHT DPI` and keeps it going while you use other screens.
- **Size:** `desktop.size = auto` means 600 pixels tall, because Android counts a screen as a
  tablet from 600dp on its shortest side ("the smallest tablet"), and as wide as the phone's
  screen shape in landscape (1332x600 on a 20:9 phone). Pinch zooms in.
- **Layout** (first start, `desktop-firstrun.sh`): one dock at the bottom, Debian style (menu,
  Terminal, Files, Thonny, Mousepad, open windows, clock); the Desktop folder shown as icons
  together with Home and the file system; no screen lock or blanking.

**Keeping it private:** Android shares two things between all apps: the network loopback and
Linux's "abstract" Unix sockets. So:
- VNC listens only on a Unix socket file in the app's private storage (`-rfbunixpath`, mode
  0600, `-rfbport -1`): no TCP port at all.
- X itself needs an abstract socket, so X uses a cookie (`~/.Xauthority`); other apps reach the
  socket but can't open windows or read keys. Another app may already use a display number
  (Termux:X11 uses `:0`), so the first free one from `:1` is used and saved in
  `/run/androlinux/display`; terminals pick it up from `/etc/profile.d/androlinux.sh`.
- The D-Bus session bus uses a socket file (`unix:path=`), not `dbus-launch`'s abstract one.

Found by running it (the first try connected to a different X server through the shared
abstract socket and was refused).

**In the app:** a small VNC client (`RfbClient.kt`: RFB 3.8, no password, Raw and CopyRect,
desktop resize, bell, clipboard to Android), the gesture engine (`GestureEngine.kt`), the
see-through keyboard (`DesktopKeyboard.kt`: Esc, Tab, Ctrl, Alt, Super, arrows, symbols, key
repeat, caps lock by double-tapping Shift) and haptics (`Haptics.kt`: Android's predefined tick,
click, double click and heavy click).

**Physical keyboard and mouse** (USB-C through OTG, or Bluetooth; `HardwareInput.kt`): keys
are sent as X keysyms using the character Android's keyboard layout gives with only Shift
applied, so Ctrl+C arrives as Ctrl and "c" and non-US layouts type the right letters. A key's
release sends the same keysym its press did. Back, volume and power stay with the phone. A
mouse bypasses the gesture engine: the pointer follows it, its buttons are used as they are
(right button = right click, with the right-click buzz), and the wheel scrolls.

**Touch, haptics and keyboard settings** live in `/etc/androlinux/input.conf`, edited with
`sudo hoodfit input set KEY VALUE` (see the README). The app re-reads the file when it changes
and skips bad lines (a typo must never leave the user without a mouse). `hoodfit input` and
`InputConfig.kt` check the same rules; the tests in both read the file shipped in the image.

| Setting | Values |
|---|---|
| `gesture.<tap, double-tap, long-press, swipe-left/right/up/down, two-finger-tap, three-finger-tap>` | `left-click`, `right-click`, `middle-click`, `double-click`, `drag`, `keyboard`, `none`, `key:COMBO`, `run:COMMAND` |
| `haptic.<left-click, right-click, middle-click, double-click, drag, key, keyboard, shortcut, bell>` | `none`, `tick`, `click`, `double`, `heavy` |
| `mouse.mode`, `mouse.speed` | `touchpad` or `direct`; 0.5–4 |
| `keyboard.opacity`, `keyboard.height` | 0.1–1; 0.25–0.6 of the screen |
| `desktop.size`, `desktop.dpi` | `auto` or `WIDTHxHEIGHT`; 72–240 |

A swipe is a quick flick (under 0.3 s, at least 48dp); slower movement moves the pointer. In
touchpad mode the flick moves the pointer on its way, so the pointer goes back to where the
flick began before clicking.

**Next:** typing other languages through the phone's own keyboard (keysyms already cover
Unicode), sending the Android clipboard to Linux, faster picture encoding (ZRLE) if Raw is too
slow on low-end phones, and a native X server later (M6).


### 2.5 Phone access from Linux (0.3; clipboard, notifications, open/share and serial built)

Linux inside proot can't touch the phone's radios or devices directly: there is no root,
no `/dev` access for Bluetooth or USB, and Android owns the Wi-Fi. The app does have that
access, so it lends it to Linux over a second private socket, `/run/androlinux/phone.sock`
(same rules as the vault: only the app's own Linux can connect). Linux gets an
`androlinux-phone` command and a small Python module, `androlinux.phone`, for scripts. Each
Android permission is asked for the first time it's used, with Android's own dialog, and
Settings → *Phone access* shows what has been used and can turn it off.

| Feature | What Linux gets | Android limits |
|---|---|---|
| Internet | Already works: Linux uses the phone's connection (Wi-Fi or mobile data) | none |
| Wi-Fi | `androlinux-phone wifi` status (network name, signal, IP), `wifi scan`; `wifi connect` opens Android's Wi-Fi panel | network names need the location permission; scans are limited to 4 every 2 minutes; since Android 10 apps can't switch Wi-Fi on or join networks silently |
| Bluetooth devices | `bt list` (paired), `bt scan`; **classic serial** (SPP/RFCOMM: Arduino HC-05, printers, OBD readers) appears as a serial port (a pty such as `/run/androlinux/tty/bt-HC05`) that `screen`, `minicom` or `pyserial` open like any serial port; **Bluetooth Low Energy**: read, write and notify on GATT characteristics from Python | needs the Nearby devices permission (Android 12+); BlueZ and `bluetoothctl` can't work inside Linux (no access to the Bluetooth chip) |
| Bluetooth keyboard, mouse, headphones | Keyboard and mouse already work on the desktop; headphones play Linux sound once audio is bridged (M6) | paired in Android's settings |
| USB devices (OTG) | USB serial (Arduino, ESP32, Raspberry Pi Pico) as a serial port, so `arduino-cli`, `esptool` and `mpremote` can program boards; USB drives through Android's file picker as a shared folder | the user approves each USB device in Android's dialog |
| Phone features | clipboard both ways, notifications (`notify-send` shows an Android notification), open a link or file in an Android app, share sheet, take a photo, location, sensors, battery, vibrate, torch, text-to-speech | each needs its own permission on first use |

Termux:API already offers many of these as `termux-*` commands; AndroLinux should provide the
same command names as aliases so existing scripts work unchanged.

**Built (December 2026):** clipboard both ways, notifications, opening links and files in
Android apps, and the share sheet: `PhoneProtocol.kt` (requests, checks, Linux-to-phone path
mapping), `AndroidPhone.kt` (the Android calls), `BridgeServer.kt` (the socket, shared with the
vault), and in Linux `androlinux-phone`, the `androlinux.phone` Python module, `notify-send` and
the Termux:API names. Android only lets the app on screen read the clipboard or open other
apps; when AndroLinux is in the background, `open` and `share` post a notification to tap
instead. Files are handed out through a FileProvider, only from inside Linux or shared storage
(symlinks pointing elsewhere and `..` are refused).

**Serial, built (December 2026):** `androlinux-phone serial list|open|close|reset|bootloader`.
- App: `SerialPorts.kt` finds USB serial devices with usb-serial-for-android (MIT; CH340, CP210x,
  FTDI, PL2303, CDC-ACM) and paired Bluetooth devices, asks Android's permission (USB dialog;
  Nearby devices for Bluetooth, through `PermissionActivity`), and connects (Bluetooth: SPP UUID,
  with an unauthenticated retry for cheap modules). Debug builds add `test-loopback`, an echo
  device, so the emulator test covers the whole path without hardware.
- Wire: `serial_open` on phone.sock turns the connection into a stream of frames (1 type byte,
  4-byte length, payload): `D` data both ways, `C` JSON settings and DTR/RTS from Linux, `E` from
  the app when the device goes away. `serial_list` and `serial_control` are ordinary requests.
- Linux: `androlinux/serial.py` keeps a pseudo-terminal per device and links it as
  `/run/androlinux/tty/<name>`. It watches the port's termios and sends baud and stop-bit
  changes; DTR/RTS go on when a program opens the port and off when it closes, like a real
  serial port with HUPCL (that resets an Arduino before an upload).
- Limits found while building: Linux pseudo-terminals always report 8 data bits and no parity,
  so those come from `--mode` (e.g. 8E1); modem-line ioctls (TIOCMSET) fail on a
  pseudo-terminal, so esptool's own reset doesn't work: `serial bootloader` does esptool's
  classic reset sequence first, then `esptool --before no_reset`. A port lives as long as the
  Linux session that opened it (proot runs with --kill-on-exit). Not yet tried with real boards.

Build order: clipboard, notifications and open-link first (no permissions, most used), then
USB serial and Bluetooth serial (makers and electronics work), then Wi-Fi status/scan, BLE,
camera, location and sensors.

---

## 3. hoodfit: virtual hardware plug-ins

`hoodfit` is a command-line tool inside Linux. It plugs remote hardware the user brings into AndroLinux and makes it plug-and-play. The GUI's Hardware screen calls the same tool.

Users who prefer can skip it entirely and use plain `ssh`, `rsync` and `sshfs`. hoodfit is a convenience layer, never a gate.

### 3.1 Commands

```bash
# Keys and tokens
sudo hoodfit keys set <provider>               # prompts for the token (recommended)
sudo hoodfit keys set <provider> --stdin       # read the token from a pipe
sudo hoodfit keys set <provider> --token "…"   # allowed, but warns: saved in shell history
sudo hoodfit keys list                         # provider names only, never the values
sudo hoodfit keys remove <provider>

# Hardware
sudo hoodfit add gpu     --ssh user@host [--port 22] [--name gpu1]
sudo hoodfit add gpu     --ssh "ssh -p 40022 root@1.2.3.4"    # paste the provider's connection line
sudo hoodfit add gpu     --ssh ubuntu@host --key-file provider.pem   # a key the provider gave you
sudo hoodfit add cpu     --ssh user@host [--name big-cpu]
hoodfit keys show <name>               # the public SSH key, to paste into a provider's SSH keys page
hoodfit register <name>                # log in once with a password and add the key (like ssh-copy-id)
sudo hoodfit add kernel  --jupyter https://host:8888 [--name remote-py]
sudo hoodfit add storage --ssh user@host:/path [--name drive]
sudo hoodfit add <type>  --plugin <plugin-name>   # use a community provider plug-in
sudo hoodfit remove <name>

# Use
hoodfit status                         # what's plugged in, online or offline, and basic specs
hoodfit test <name>                    # check connection and hardware (e.g. nvidia-smi)
hoodfit run --on <name> -- <command>   # sync files, run remotely, bring results back
hoodfit shell <name>                   # open an SSH shell on that machine
hoodfit sync <name> --push|--pull [--dir .]   # send or fetch files with remote storage
hoodfit plugins                        # list installed plug-ins
```

**SSH keys, end to end** (checked December 2026 against a real SSH server in the same Linux):
`add` makes an ed25519 key pair; the private key goes only into the vault, and the public key
is printed (and kept in the hardware list, so `keys show` can print it again). The user pastes
it into the provider's SSH keys page, or `hoodfit register` adds it to the machine's
`~/.ssh/authorized_keys` over one password login. `--key-file` instead copies a key the
provider issued into the vault (passphrase-protected keys are refused, with the command to
make a copy without one). Every later connection gets the key as a temporary 0600 file that is
deleted right after.

Storage is synced, not mounted: mounting (sshfs, rclone mount) needs FUSE,
which apps can't use on unrooted Android. S3-compatible storage is planned
as a plug-in.

`--keys "YOUR TOKENS HERE"` style is supported for convenience but discouraged, because the token ends up in the shell history and the process list. The prompt and `--stdin` forms avoid that.

### 3.2 How `hoodfit run` works

1. Hash the files on both sides (sha256) and upload only what changed (tar over SSH; the remote needs only coreutils, find and tar, not rsync). `.git`, `__pycache__` and patterns in `.hoodfitignore` stay on the phone.
2. Run the command on the target machine in `~/androlinux-jobs/<job-id>/`.
3. Stream the output live to the terminal.
4. Copy new and changed files back into the local folder.
5. If the target can't be reached: fail clearly, or run locally with `--fallback local`.

### 3.3 Key handling

- Tokens and SSH private keys are passed through the local control socket to the Android **key vault** (encrypted with the Android Keystore).
- They are never written into the Linux filesystem or any synced folder.
- For SSH, `hoodfit` generates an ed25519 key pair and shows the public key for the user to add at their provider. The private key stays in the vault, and the app makes it available to `ssh` only while a hoodfit connection is in use (agent-style).
- Optional vault PIN (off by default): if the user sets one, it's needed for `keys set`, `add` and `remove`, like a password on a keyring.

### 3.4 Plug-ins are apt packages

Community providers are packaged as small Debian packages from the project's signed apt repository:

```bash
sudo apt install hoodfit-plugin-generic-ssh-gpu
sudo apt install hoodfit-plugin-jupyter
sudo apt install hoodfit-plugin-s3-storage
```

Each package installs a manifest in `/usr/share/hoodfit/plugins/`:

```yaml
name: generic-ssh-gpu
type: gpu
connect: ssh
needs_key: ssh            # ssh | token | none
check: nvidia-smi --query-gpu=name,memory.total --format=csv,noheader
workdir: ~/androlinux-jobs/{job}
run: "cd {workdir} && {command}"
```

Plug-in rules for the official repository:
- The manifest is reviewed by maintainers before it's accepted.
- No plug-in may collect data beyond what the connection needs.
- Provider-specific plug-ins must follow the provider's terms of service and use only official APIs.

### 3.5 What plugged-in hardware can and can't do

| Good fit (jobs) | Not a fit (live, interactive) |
|---|---|
| Model training, data processing | Drawing the desktop or windows |
| 3D rendering (Blender CLI), video encoding | Mouse, keyboard, touch handling |
| Compiling large projects | Speeding up the phone's own apps |
| Long notebook runs (remote kernel) | Anything needing a reply within milliseconds |

---

## 4. Safety and privacy

- No analytics or tracking in the app.
- Nothing leaves the phone unless the user explicitly plugs something in.
- The status bar always shows connected external machines.
- One switch to unplug all external hardware at once.
- Collects no personal data, so there's nothing to leak or sell.

---

### 4.1 Key vault protocol

hoodfit talks to the vault over a Unix socket, `/run/androlinux/vault.sock`
inside Linux, one JSON object per line. Operations: `ping`, `status`, `list`,
`get`, `set`, `remove`, `pin_check`. Reading a secret needs no PIN (jobs must
run); changing or deleting one needs the PIN when set, with a 30-second lockout
after 5 wrong tries. The app checks that the connecting process runs as its own
user. `hoodfit/hoodfit/devvault.py` implements the same protocol for development,
and a shared test vector keeps the PIN hash format identical in both.

---

## 5. Distribution

- Direct APK and F-Droid from day one.
- Google Play is not the first channel:
  - Termux no longer updates its Play version because of Play policy changes.
  - Play's Device and Network Abuse policy forbids downloading executable code from outside Play, except in VMs and interpreters; a Linux userland may or may not be judged to fit that exception.
  - The always-on Linux service uses the `specialUse` foreground service type. Play requires a written declaration and a demo video for it in Play Console.
- Offline sharing: let one phone or PC hand the Linux image to other phones over Wi-Fi or SD card, saving everyone's mobile data.

### 5.1 Platform findings (December 2026)

From testing the app in an Android 9 emulator and reading upstream reports:

| Issue | Effect | What AndroLinux does |
|---|---|---|
| 16 KB memory pages (Android 15+ devices; Play requires it for updates from February 2027) | Native libraries must be 16 KB aligned | Bundled proot files are already aligned (checked with `readelf`); our own build links with `-z max-page-size=16384` |
| proot assertion crash (`IS_IN_SYSENTER`) with its seccomp speed-up, seen on the emulator; a fork hang is reported on an Android 16 device (termux/proot #397) | Linux stops during setup | Setup retries automatically in compatibility mode (`PROOT_NO_SECCOMP=1`); a switch in Settings too |
| Android's app seccomp filter blocks `readlink` on x86_64 | `realpath` fails, so `apt` can't read its status file | Patched proot emulates it as `readlinkat` (`android/scripts/proot-patches/`, built by `build-proot.sh`). ARM64 has no `readlink` syscall, so phones aren't affected |
| Interrupted setup (phone off, app killed) | Linux unpacked but base tools missing | Setup counts as done only after first-run finishes, and resumes without re-downloading |
| Old kernels (Android 9 emulator: Linux 4.4) | Some newer syscalls missing | Works with the fixes above; keep testing on old cheap phones |

Testing commands without the app (`adb shell run-as …`) skips Android's per-app seccomp
filter. Always confirm a fix inside the app itself.

---

## 6. Roadmap

| Milestone | Deliverable |
|---|---|
| **M1: Shell** | App unpacks Debian, opens a terminal through proot, `sudo apt` works |
| **M2: Desktop** | VNC display, touch-to-mouse, one GUI app running (e.g. Thonny). **Built** (§2.4): Xfce, gestures, haptics, see-through keyboard, `hoodfit input` |
| **M3: GUI** | Compose launcher, setup wizard, app packs, shared folders |
| **M4: hoodfit** | `keys`, `add`/`remove`, `status`, `run` over SSH; key vault |
| **M5: Plug-ins** | Signed apt repository, first community manifests, Hardware screen in the GUI |
| **M6: Polish** | Native X11, audio, external display, armv7 build, offline image sharing |
| **App Center** (proposal, 0.3) | Install and update apps from official sources with one tap; community catalog with an update bot (§6.2) |
| **Phone access** (0.3; clipboard, notifications, open/share, USB and Bluetooth serial built) | Bluetooth, Wi-Fi, USB serial, clipboard, notifications and sensors for Linux through the app (§2.5) |
| **M7: Virtual capacity** | Find plugged-in machines and give heavy jobs to them automatically; manage VMs on remote hosts |

### 6.1 Virtual capacity (M7)

The base product is plain Linux for learning and building. Extra capacity comes later, in steps:

1. **Automatic placement for heavy jobs.** `hoodfit run --auto -- <cmd>` picks a machine:
   a plugged-in GPU for jobs tagged `render` or `train` (Blender, ffmpeg, PyTorch),
   otherwise the phone. If nothing is reachable it runs locally. Plug-ins report
   capacity (cores, RAM, GPU, load) through their `check` command.
2. **Finding services.** Machines on the same Wi-Fi announce themselves over mDNS
   (`_hoodfit._tcp`). `hoodfit discover` lists them, and the user still confirms
   with `hoodfit add` before anything is trusted.
3. **VMs on remote hosts.** A `libvirt` plug-in type drives `virsh` over SSH
   (`virsh -c qemu+ssh://user@host/system`), so users can create, start and stop VMs
   on hardware they own or rent, and plug the VM in as a machine.

**Not on the phone:** unrooted Android gives apps no KVM, so a VM inside AndroLinux
would be pure QEMU emulation: too slow to be useful. Rooted phones with KVM
(some Pixels with pKVM) may be revisited later.


### 6.2 App Center (proposal for 0.3)

An app store inside AndroLinux for people used to Windows or phones: pick an app, press
**Install**, and it appears on the desktop and in the dock. It hosts no software. Each entry
only says where the app's *official* download is and how to install it, and the install runs
the same commands a Linux user would type (`apt`, `curl`, `pip`), just automatically.

**Catalog:** a community Git repository of small recipe files, reviewed like plug-ins:

```yaml
name: VS Code
id: vscode
category: Coding
summary: Code editor from Microsoft
homepage: https://code.visualstudio.com
arch: [arm64, amd64]
size_mb: 350
install:
  type: apt-repo                     # the vendor's own signed apt repository
  key: https://packages.microsoft.com/keys/microsoft.asc
  key_fingerprint: BC528686B50D79E339D3721CEB3E94ADBE1229CF
  source: "deb https://packages.microsoft.com/repos/code stable main"
  packages: [code]
launch: code --no-sandbox
```

**Install types, safest first:**

| Type | Example | How it's checked |
|---|---|---|
| `apt` | Thonny, GIMP, LibreOffice | Debian's own signatures |
| `apt-repo` | VS Code, Firefox (Mozilla's repository) | vendor's key, pinned by fingerprint in the recipe |
| `download` | a vendor's `.tar.gz` or `.deb` | official HTTPS link plus pinned SHA-256; a new version means a reviewed update to the recipe |
| `pip` / `npm` | Jupyter, a Python library | the package index, version pinned |
| `script` | a vendor's official `install.sh` | only with a pinned SHA-256, and reviewers read the script |

**Commands** (the GUI is a front end to them, like the Hardware screen is for hoodfit):

```bash
androlinux-apps search editor
androlinux-apps info vscode          # what it will download, from where, and how big
sudo androlinux-apps install vscode  # installs, adds a Desktop icon and a dock launcher
sudo androlinux-apps remove vscode
androlinux-apps list --installed
```

**Community-maintained, always up to date:**
- The catalog lives in its own public repository. Anyone can add an app by pull request;
  each recipe names its maintainers, and catalog maintainers review every change.
- A bot runs daily: for each recipe it checks the official source for a new version (the
  vendor's apt repository, GitHub releases, the download page's checksum file), then opens a
  pull request with the new version and SHA-256. CI installs the recipe on arm64 and amd64 in
  an emulator and marks it "works on phone". A maintainer merges it.
- The app fetches the catalog index signed with the catalog's key, so a tampered mirror is
  refused. Recipes that keep failing are marked broken, and abandoned ones are hidden.
- On the phone: `sudo androlinux-apps update` runs `apt upgrade` and updates non-apt apps whose
  recipe has a newer version. The GUI has an **Updates** tab with *Update all*, and can check
  daily on Wi-Fi (the user's choice) and show a notification.
- Every app page has *Report a problem*, which opens an issue in the catalog repository.

**No gatekeeping:** it's the user's computer. The catalog only decides what is listed;
`apt`, `curl` and `pip` keep working for anything else. Downloads are cached so one phone or
PC can share them over Wi-Fi or SD card, saving mobile data.

**What can't be listed** (it doesn't work inside proot, which has no systemd, FUSE or
sandboxing namespaces): Snap, Flatpak and AppImage packages, and apps that are x86-only
(unless they run under Box64 later). Electron apps need `--no-sandbox`, which the recipe's
`launch` line adds. The catalog's CI should install every recipe in an emulator and mark which
ones work on a phone.

---

## 7. Open questions

1. Final name of the CLI: `hoodfit`, or something else?
2. Support 32-bit (armv7) phones from the start, or later?
3. ~~License~~: decided, GPL-3.0 for the whole repository (December 2026). Plug-in manifests
   in other repositories may choose their own license.
4. Who maintains the apt repository's signing key, and how is it rotated?
5. Governance: how maintainers are chosen and how plug-ins are reviewed.
6. Batch services with their own APIs (for example a Kaggle plug-in using Kaggle's
   official API) need a new `connect` type besides `ssh` and `jupyter`.

---

## Prior work to learn from

Termux, proot-distro, UserLAnd, Andronix, Termux:X11, postmarketOS.
