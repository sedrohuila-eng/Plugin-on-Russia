# Third-Party Licenses

## BusyBox

This project bundles pre-built BusyBox binaries (`app/src/main/jniLibs/*/libbusybox.so`)
for `arm64-v8a`, `armeabi-v7a`, and `x86_64`.

- **Version:** BusyBox v1.34.1 (meefik build, 2022-01-01), compiled with the
  Android NDK against bionic libc so it is compatible with the Android
  seccomp-BPF filter applied to regular app processes.
- **Upstream binaries:** https://github.com/meefik/busybox
- **License:** GNU General Public License version 2 (GPL-2.0). See
  https://www.gnu.org/licenses/old-licenses/gpl-2.0.html for the full text, and
  `LICENSE-GPL2.txt` in this directory for a local copy.
- **Source code:** The corresponding BusyBox source code is available at
  https://busybox.net/ and the Android-specific build recipe at
  https://github.com/meefik/busybox.

In accordance with the GPL-2.0, the BusyBox binaries are aggregated with this
project but remain separate works; users are entitled to the source code of
BusyBox on request.
