<div align="center">
  <img src="Banner.png" alt="ForgeROM Banner" width="100%" />

  <br /><br />

  <h1>ForgeROM</h1>
  <p><strong>Find official custom ROMs & recoveries for your Android device — safely, cleanly, and fast.</strong></p>

  <p>
    <a href="https://github.com/forgerom/ForgeROM/releases">
      <img src="https://img.shields.io/badge/Release-v0.9.0--beta-2563EB?style=for-the-badge&logo=github&logoColor=white" alt="Release" />
    </a>
    <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android" />
    <img src="https://img.shields.io/badge/Kotlin-2.0-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin" />
    <img src="https://img.shields.io/badge/Jetpack_Compose-UI-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" />
    <a href="LICENSE">
      <img src="https://img.shields.io/badge/License-GPL--3.0-orange?style=for-the-badge" alt="License" />
    </a>
  </p>

  <p>
    <a href="#features">Features</a> •
    <a href="#screenshots">Screenshots</a> •
    <a href="#modes">Modes</a> •
    <a href="#supported-sources">Sources</a> •
    <a href="#disclaimer">Disclaimer</a>
  </p>
</div>

---

## Overview

**ForgeROM** is an open-source Android utility that detects your exact device codename, checks readiness requirements, and searches **official** custom ROM and recovery sources directly from your phone.

Whether you just want to browse verified builds or optionally queue a `.zip` install with **TWRP / OrangeFox** OpenRecoveryScript, ForgeROM keeps the process transparent and safe—with **no automatic data wipes**.

---

## Features

* **Automatic & Manual Device Detection** — Reads your device model and codename automatically, or lets you search Google's supported devices list manually (cached locally for offline convenience).
* **Official Source Search** — Finds verified builds from trusted ROM and recovery projects without sketchy mirrors.
* **Built-in Downloader & Verification** — Downloads files through Android's `DownloadManager` with live progress, HTTPS host filtering, ZIP header (`PK`) checks, and **SHA-256** verification.
* **Phone Readiness Check** — Quickly checks battery level, free storage, developer options, USB debugging, OEM unlocking, bootloader status, A/B slot layout, and Project Treble support.
* **Optional Root & OpenRecoveryScript Tools** — For rooted users with TWRP or OrangeFox, queues `install <zipPath>` safely and supports picking local `.zip` files.
* **Bilingual Interface** — Full English and Turkish support out of the box.

---

## Modes

ForgeROM runs in two clear modes so you always stay in control:

| Mode | Root Required? | What It Does |
| :--- | :---: | :--- |
| **Suggest Only** *(Default)* | No | Reads basic device info, searches official sources, and downloads files to your `Downloads` folder. Never modifies your system. |
| **Root Mode** *(Advanced)* | Yes | Adds `sha256sum` verification fallback, OpenRecoveryScript install queuing for TWRP/OrangeFox, local `.zip` picking, and reboot to recovery. **Never wipes or formats data automatically.** |

---

## Supported Sources

* **Custom ROMs:** LineageOS, crDroid, Evolution X, PixelOS
* **Custom Recoveries:** TWRP, OrangeFox Recovery

---

## Screenshots

<div align="center">
  <table>
    <tr>
      <td align="center">
        <img src="res/Main_ss.jpg" width="230" alt="Main Screen" /><br />
        <sub><b>Home & Search</b></sub>
      </td>
      <td align="center">
        <img src="res/Check_ss.jpg" width="230" alt="Phone Check Screen" /><br />
        <sub><b>Phone Readiness Check</b></sub>
      </td>
      <td align="center">
        <img src="res/Settings_ss.jpg" width="230" alt="Settings Screen" /><br />
        <sub><b>Settings</b></sub>
      </td>
      <td align="center">
        <img src="res/Install_ss.jpg" width="230" alt="Install Screen" /><br />
        <sub><b>Installing Menu</b></sub>
      </td>
    </tr>
  </table>
</div>

---

## Disclaimer

> **Proceed at your own risk.**
> Unlocking a bootloader or flashing a custom ROM can wipe your data or brick your device if done incorrectly. Always back up your files and verify your exact model number before flashing.
>
> *Note: TWRP/OrangeFox may automatically reboot to system after completing an OpenRecoveryScript. If you need to wipe/format data (for example, when switching from stock or another ROM), flash manually in recovery instead.*

---

## Contributing & Issues

Found a bug or want to suggest a feature for **v1.0**? Feel free to open an issue or submit a pull request on GitHub!

<div align="center">
  <sub>Made with Kotlin & Jetpack Compose for the Android modding community.</sub>
</div>

## Attribution & Brand Notice

ForgeROM is licensed under the **GNU General Public License v3.0 (GPLv3)**. You are free to fork, modify, and redistribute the source code under the terms of GPLv3.

However, under **Section 7 of GPLv3**, please note the following additional terms:
- **Attribution:** Forks and derivative works must preserve the original copyright notice and clearly credit the original project (**ForgeROM**) and author (**[Muratcan Yücepur / Galaxy-Expert](https://github.com/Galaxy-Expert)**) with a link back to this repository.
- **Name & Branding:** The **ForgeROM** name, logo, app icon, and banner are **not** licensed under GPLv3. Forks and redistributed modified builds must use a different name and icon so they are not misrepresented as the official release.
