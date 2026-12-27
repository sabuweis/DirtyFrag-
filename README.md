# DF 1.15 — background-only build

This is a UI-free variant of DirtyFrag (CVE-2026-43284). It keeps only the boot
receiver, SU-manager selection, exploit runner, three embedded kernel modules and
the bootstrap. There is no launcher icon, app drawer entry, settings screen,
Quick Settings tile, dialer entry, font, image or AndroidX/Material dependency.

## Use

1. Install the APK and an SU manager that ships `libksud.so`.
2. A newly installed app is stopped by Android and cannot receive boot broadcasts.
   Activate it once, without displaying a UI:

   ```sh
   adb shell am start -n com.li.df/.MainActivity
   ```

   The invisible activity finishes immediately. Alternatively, start the receiver
   directly for one run (the activity is still required once after a force-stop):

   ```sh
   adb shell am broadcast -a android.intent.action.BOOT_COMPLETED -n com.li.df/.BootReceiver
   ```

3. Reboot. `BootReceiver` runs the exploit automatically. No UI is shown.

The manager is selected on every boot in this order:

1. `me.li.coresu` (CoreSU)
2. `me.weishu.kernelsu` (stock KernelSU)
3. Any other installed app shipping `libksud.so`, ordered by package name

The selected package is written to device-protected preferences immediately before
the exploit starts, so the bootstrap reads the same manager.

## Included kernel modules

- `dfroot-android15-6.6.ko`
- `dfroot-android16-6.12.ko`
- `dfroot-android17-6.18.ko`

The original KMI fallback behavior is retained. Unsupported kernels stop at the
exploit; there is no visible error UI, only logcat (`tag df` / `dfroot`).

## Source map

- `BootReceiver.java`: boot handling, manager priority, wake lock and run
- `ExploitRunner.java`: manager library staging and IPsec setup
- `MainActivity.java`: invisible one-time activation, immediately finishes
- `exp.c`, `libcxx.S`, `elf_parser.c`, `splicehelper.c`: exploit chain
- `bootstrap.c`: preferences, zygote environment, read-only partitions, `ksud late-load`
- `lkm/dfroot.c`: kernel module source

`disable_modules` has been removed along with its UI: the bootstrap no longer
disables installed KSU modules based on a stale preference. Autorun is always on;
there is deliberately no failed-run interlock, so each boot retries.

Root remains ephemeral and disappears on reboot. This app is a normal installed
package, not a privileged system app; it remains visible in Android's app list.

## Build

```sh
./gradlew :app:assembleRelease
```

The workflow builds on every branch push. Release signing uses `KEYSTORE` when
available, an existing `app/keystore.jks`, or a generated CI keystore otherwise.
The APK is written to `app/build/outputs/apk/release/dirtyfrag.apk`.

## Credits

- Upstream project and exploit chain: https://github.com/diabl0w/DFRoot
- Original PoC and various code: https://github.com/lsposed/lspromise
- SELinux permissive kernel modules and various code: https://github.com/polygraphene/DFReroot
- Unprivileged XFRM socket method: https://github.com/combeng6th/DirtyInit
