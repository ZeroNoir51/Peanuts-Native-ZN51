# JSch: the SSH and SFTP library of cloud saves

<!-- zn51: this folder is the zn51 fork's; neither Peanuts Native nor Banana Native has it. -->

Cloud saves (`android/app/src/main/java/dev/peanuts/cloud/`) reach a seedbox over SFTP with [JSch](https://github.com/mwiede/jsch), the maintained
fork of JCraft's library, package `com.jcraft.jsch`. Upstream: tag `jsch-2.28.10`, commit `fb58492017656151632d9130ac3c0b74ae8e077c`,
`src/main/java/`, **unmodified**, plus `Version.java` made from `src/main/java-templates/` with its version filled in (`2.28.10`), as the library's
own build does. License: BSD-style, see [LICENSE.txt](LICENSE.txt); the bundled JZlib and jBCrypt parts: [LICENSE.JZlib.txt](LICENSE.JZlib.txt),
[LICENSE.jBCrypt.txt](LICENSE.jBCrypt.txt).

`android/app/build.gradle` adds `java/` to the app's Java sources, so the library is compiled with the launcher. Nothing is downloaded at build time.

Left out, because they need libraries the app does not ship (JSch loads its algorithms by name and drops the ones whose class is missing):
`bc/` (Bouncy Castle), `jgss/` (Kerberos), `Log4j2Logger`, `Slf4jLogger`, `JUnixSocketFactory`, `PageantConnector`, `SSHAgentConnector`.
The multi-release folders (`java9/` … `java24/`) are left out too: Android reads the base classes only. So the app offers no ssh-ed25519, no
curve25519 key exchange and no chacha20 cipher; it logs in with ECDSA P-256 and agrees on ECDH and AES, which OpenSSH servers offer by default.
