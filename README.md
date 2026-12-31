# AndroLinux

**A real Linux computer, running as an app on an Android phone.**

Many people don't have a laptop, but nearly everyone has a phone. AndroLinux turns that phone into a computer: install the app, finish the setup, and you get a full Linux system with a terminal, `sudo apt`, Python, notebooks, an office suite and a browser. Use it to learn, to code, or for real work.

AndroLinux is a **community project**. It is free, open source, works offline, and has no company servers.

---

## The idea in one picture

```
Android (the outer world)
└─ AndroLinux app
   └─ Linux (the world inside): Debian ARM64
      ├─ Runs everything on the phone, offline
      └─ hoodfit: plug in extra "virtual hardware" you bring yourself
           ├─ a rented GPU (over SSH)
           ├─ a bigger CPU / more RAM (over SSH)
           ├─ a remote Jupyter notebook kernel
           └─ remote storage
```

**It runs everything. Only the scale changes.** The same commands work whether a job runs on the phone or on hardware you plugged in.

---

## Features

- **Full Linux:** Debian ARM64 with `sudo apt install` and the normal Linux tools.
- **No root needed:** runs as an ordinary Android app (via proot).
- **Offline first:** after setup, everything works without internet.
- **Touch-friendly GUI:** a launcher, setup wizard and settings built for phones.
- **A real desktop:** Xfce with a Debian-style dock and your Desktop folder as icons, sized like
  the smallest tablet. Touch is the mouse, haptics tell left and right clicks apart, and a
  see-through keyboard lets you see the screen while you type.
- **Bring your own hardware (BYOK):** rent or own a GPU or server, plug it in with one command, and unplug it any time.
- **Community plug-ins:** hardware providers are described by small manifest files, installed with `apt`.
- **Private by design:** no tracking. Keys and tokens are stored encrypted on the phone.

---

## Quick start

1. Install AndroLinux (APK / F-Droid; Google Play to be decided).
2. Open it and follow the setup wizard. It downloads the Linux image once (about 300 MB–1 GB depending on the app packs you choose).
3. Use it like any Linux computer:

```bash
sudo apt update
sudo apt install python3-numpy
python3
```

### It's just Linux: anything a terminal can run, runs

If it runs in a Linux terminal on ARM64, it runs in AndroLinux. For example:

| Kind | Examples |
|---|---|
| Languages | Python, Node.js, Go, Rust, C/C++ (gcc, clang), Java |
| Editors | nano, vim, neovim, emacs |
| Dev tools | git, make, cmake, ssh, tmux, Docker clients |
| Notebooks | JupyterLab, Jupyter Notebook |
| AI coding agents | Claude Code and other terminal-based tools, using your own account or API key |
| Desktop apps | LibreOffice, Firefox, Thonny, GIMP (through the GUI) |

```bash
# Example: Claude Code (bring your own Anthropic account or API key)
curl -fsSL https://claude.ai/install.sh | bash
claude
```

Limits come from the phone, not the system: CPU speed, RAM and storage. When a job needs more, plug in hardware.

### Plugging in extra hardware (optional)

```bash
# Add a rented GPU machine you can reach over SSH: hoodfit makes a key and shows the
# public half to paste into the provider's "SSH keys" page
sudo hoodfit add gpu --ssh user@gpu.example.net
#   ...or paste the provider's connection line:  --ssh "ssh -p 40022 root@1.2.3.4"
#   ...or use a key file the provider gave you:  --key-file ~/Downloads/provider.pem
hoodfit keys show gpu        # print the public key again
hoodfit register gpu         # or let hoodfit add it, logging in once with the password

# Or save a provider token (you'll be prompted, so it stays out of shell history)
sudo hoodfit keys set my-provider

# Run a job on it: same command, bigger machine
hoodfit run --on gpu -- python3 train.py

# See what's plugged in
hoodfit status
```

### The desktop: touch, haptics and keyboard, set from the terminal

Tap **Desktop** in the app (the first time, it offers to install it). Out of the box:

| Touch | Does | Buzz |
|---|---|---|
| tap | left click | tick |
| quick swipe right | right click | double |
| quick swipe left | left click | tick |
| long press, then move | hold the left button and drag | heavy |
| two-finger tap | right click | double |
| two-finger drag / pinch | scroll / zoom the screen | |
| quick swipe up (or the ⌨ button) | see-through keyboard | click |
| three-finger tap | applications menu (`alt+f1`) | click |

Every gesture, buzz and keyboard setting is one line in `/etc/androlinux/input.conf`,
changed from the terminal the same way as hardware:

```bash
hoodfit input help                                   # every setting and choice
sudo hoodfit input set gesture.swipe-right middle-click
sudo hoodfit input set gesture.swipe-down key:ctrl+alt+t
sudo hoodfit input set gesture.three-finger-tap run:thonny
sudo hoodfit input set haptic.right-click heavy
sudo hoodfit input set keyboard.opacity 0.3          # more see-through
sudo hoodfit input set mouse.mode direct             # pointer under your finger
hoodfit input export > my-touch.conf                 # share yours
sudo hoodfit input import my-touch.conf
```

**A real keyboard and mouse:** plug a USB keyboard or mouse into the phone's USB-C port
(directly, or through a small USB-C to USB-A adapter or hub), or pair Bluetooth ones. On
the desktop every key goes to Linux like on a laptop (Ctrl+C, Alt+Tab, F-keys, arrows, the
Windows key), the mouse pointer goes where the mouse is, and the wheel scrolls. The
terminal screen already worked with keyboards. With a USB-C hub that has HDMI and a phone
that supports video out, the phone becomes a small desktop computer.

The app picks up changes within a couple of seconds. From a terminal you can also run
`androlinux-desktop start|stop|status`, and programs started in the app's terminal open
their windows on the desktop.

### SSH

The `ssh` client is included: `ssh user@server`, `scp`, `rsync` and Git over SSH work as on
any Linux. To SSH *into* the phone from another computer, use Dropbear on a port above 1024
(Android doesn't let apps use lower ports):

```bash
sudo apt install dropbear-bin
mkdir -p ~/.ssh && cat my-laptop-key.pub >> ~/.ssh/authorized_keys
dropbear -R -p 8022               # then from the laptop: ssh -p 8022 root@<phone's Wi-Fi IP>
```

Debian's OpenSSH server (`openssh-server`) runs commands and `scp`, but its interactive
sessions fail inside an app: it needs `UsePAM no`, and it stops when Android refuses its
Linux audit log. Dropbear has neither problem.

### Using the phone from Linux

Programs in Linux can use the phone through the app:

```bash
androlinux-phone notify "Training finished" "accuracy 0.93"   # a phone notification
androlinux-phone clipboard set "copied from Linux"            # or: some-command | termux-clipboard-set
androlinux-phone clipboard get
androlinux-phone open https://www.debian.org                  # in the phone's browser
androlinux-phone open ~/report.pdf                            # in an Android app
androlinux-phone share --file ~/photo.png                     # Android's share sheet
```

From Python: `from androlinux import phone; phone.notify("Done")`. `notify-send` and Termux:API's
names (`termux-clipboard-get`, `termux-notification`, `termux-open-url`, `termux-share`...) work too,
so existing scripts run unchanged.

**Serial devices (Arduino, ESP32, Raspberry Pi Pico, USB-serial adapters, Bluetooth modules):**
plug the board into the USB-C port (with an adapter if its cable is USB-A), or pair a Bluetooth
serial module (HC-05, HC-06, an ESP32 running BluetoothSerial) in Android's Bluetooth settings.
Then:

```bash
androlinux-phone serial list                    # usb-1002  usb  Arduino Uno (2341:0043 Cdc)
androlinux-phone serial open usb-1002 --name uno
screen /run/androlinux/tty/uno 115200           # or minicom, picocom, pyserial, mpremote
arduino-cli upload -p /run/androlinux/tty/uno --fqbn arduino:avr:uno sketch/
androlinux-phone serial bootloader uno && esptool --port /run/androlinux/tty/uno --before no_reset write_flash 0x0 fw.bin
androlinux-phone serial close uno
```

The phone asks once to allow each USB device, and once for Bluetooth. The port's baud rate
follows the program; devices that need parity (e.g. Modbus 8E1) are opened with `--mode 8E1`.
A port stays open while the terminal that opened it is running. Wi-Fi status and Bluetooth
Low Energy come next ([design](docs/DESIGN.md), §2.5).

See [docs/DESIGN.md](docs/DESIGN.md) for the full design and the `hoodfit` command reference.

---

## What AndroLinux is not

- **Not a cloud service.** The project runs no servers and handles no payments. Users pay their own providers directly.
- **Not a remote GPU for the desktop.** Plugged-in hardware speeds up *jobs* (training, rendering, compiling, data work). The screen itself always renders on the phone.
- **Not an Android replacement.** Android stays underneath, and AndroLinux is an app.

---

## Phone requirements (target)

| | Minimum | Recommended |
|---|---|---|
| Android | 8.0 | 12 or newer |
| CPU | ARM64 (armv7 build planned) | Recent Snapdragon / Dimensity / Tensor |
| RAM | 3 GB | 6 GB or more |
| Free storage | 4 GB | 16 GB or more |
| Extras | — | USB-C video out + keyboard/mouse for a desk setup |

---

## Download

Each [release](https://github.com/pkapka-org/androlinux/releases) holds:

| File | What it is |
|---|---|
| `androlinux-debug.apk` | The app (phones: arm64; also x86_64 emulators and Chromebooks) |
| `androlinux-rootfs-arm64.tar.xz` | The Linux image for phones |
| `androlinux-rootfs-amd64.tar.xz` | The Linux image for x86_64 devices |
| `manifest-<arch>.json`, `*.sha256` | Size and checksum the app checks before unpacking |

The app downloads the right image from the latest release by itself. To save mobile data,
one person can download the image once and share the file; the setup screen accepts it.

Everything lives in this one repository for now. Community hardware plug-ins may move to
their own repository later.

---

## Project layout and tests

| Folder | What's in it |
|---|---|
| `hoodfit/` | The `hoodfit` command (Python, standard library only), dev key vault, plug-in manifests, tests |
| `rootfs/` | `build_rootfs.py` (builds the Linux image without root) and `overlay/` (sudo helper, first-run setup, app packs, apt settings) |
| `android/` | The Android app (Kotlin, Jetpack Compose): setup, Linux session service, key vault bridge, terminal, hardware screen |
| `docs/` | Design spec |

`./run-tests.sh` runs the Python tests, checks the shell scripts, and runs the Kotlin
unit tests when an Android SDK is set up.

To build the app (needs Java 17+, the Android SDK and `patchelf`):

```bash
cd android
echo "sdk.dir=/path/to/android/sdk" > local.properties
sh scripts/fetch-proot.sh      # Termux's proot and its libraries, for arm64 and x86_64
ANDROID_NDK_HOME=/path/to/ndk sh scripts/build-proot.sh x86_64   # patched proot (see below)
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
```

`build-proot.sh` compiles proot from source with the fixes in `scripts/proot-patches/`.
The x86_64 build needs it: Android blocks the `readlink` system call there, which breaks
`apt` with Termux's prebuilt proot. ARM64 phones work with either.

To test in an emulator, serve the images from your computer and point a debug build at it
(debug builds allow plain HTTP to `10.0.2.2` only):

```bash
python3 -m http.server 8000 --bind 127.0.0.1    # in the folder with manifest-<arch>.json
./gradlew assembleDebug -Pandrolinux.rootfsBaseUrl=http://10.0.2.2:8000/
```

To build the Linux image:

```bash
python3 rootfs/build_rootfs.py fetch --out work/base-arm64.tar.xz
python3 rootfs/build_rootfs.py build --base work/base-arm64.tar.xz --out work
```

Add `--arch amd64` to both commands for the x86_64 image.

To try the image on an x86 Linux desktop, use Termux's proot (built from
[source](https://github.com/termux/proot)) with `qemu-aarch64`. Debian's packaged
proot 5.1 is too old: it doesn't handle the `faccessat2` system call, so `apt install`
fails with a dpkg access error. `rootfs/run-on-desktop.sh` runs it.

### Tests on devices

`android/app/src/androidTest/.../SetupOnDeviceTest.kt` goes through setup the way a person
would, then checks `apt`, Python, `realpath` and hoodfit inside the app's own process.

- **Emulator or USB phone:** `sh android/scripts/run-device-test.sh <image.tar.xz>`
- **GitHub Actions:** every push runs the unit tests; pushes to `main` also run the device
  test in an Android 14 x86_64 emulator (logs and screenshots are saved with the run).
- **Real phones in Firebase Test Lab:** `sh android/scripts/firebase-test.sh <arm64 image>`
  (instructions at the top of the script).

## Contributing

We need:
- Android (Kotlin) developers
- GUI and UX designers, especially for young users
- Linux packagers (rootfs, apt repository)
- Plug-in authors for GPU, compute and storage providers
- Testers with **cheap and old phones**
- Translators

Open an issue or a pull request. Please read [docs/DESIGN.md](docs/DESIGN.md) first.

## License

AndroLinux is free software under the [GNU General Public License v3.0](LICENSE): anyone may
use, study, share and change it, and changed versions they share must stay under the same
license with their source available.

Parts made by others keep their own licenses: proot (GPL-2.0 or later; our patch in
`android/scripts/proot-patches/` is under the same terms), Termux's terminal libraries
(Apache-2.0) and the Debian packages in the Linux image (each package's own license, listed in
`/usr/share/doc/<package>/copyright`).
