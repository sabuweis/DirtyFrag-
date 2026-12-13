# Changelog

## 1.12

vivo / iQOO module port. The kernel-module set now ships the vivo/iQOO build's images verbatim; the exploit chain, the log
markers and the app-side flow are untouched, and the card-key gate stays where it was.

### Engine - kernel modules taken from the vivo/iQOO build
- the eight embedded modules were replaced 1:1 with the binaries extracted from the vivo/iQOO
  build, and a ninth one was added: `dfroot-android12-5.10-vivo.ko`, vermagic
  `5.10.246-gki-g8c3d0d7851ff SMP preempt mod_unload modversions vivo aarch64`
- that image is the older LKM revision: it drives `ksud late-load` from the module itself, so the
  bootstrap's late-load runs a second time. Both the vivo build and this release tolerate it - the
  run is judged by `/dev/df`, not by how many times ksud was invoked
- new table row `android12-5.10-vivo`, placed **before** the generic 5.10 image, so a bare
  `(major, minor)` walk lands on it exactly like the vivo build did
- selection is vendor-aware: if a device's `MANUFACTURER`/`BRAND` appears as a token in an image's
  vermagic, that image wins on its kernel line whatever Android release the device runs. Every
  other device keeps the plain table walk, unchanged; with no `--vendor` the app behaves exactly
  like the vivo build
- why it is the token, not the version: with `CONFIG_MODVERSIONS` the loader compares only the
  half of `vermagic` after the first space, so `5.10.233` vs `5.10.246` never blocks a load while
  the extra `vivo` token always does ("version magic ... should be ...")
- `lkm/dfroot.c` in this repo is the 4.1 source and does **not** build the vivo image - that one is
  a binary-only drop, kept so vivo-built kernels can load anything at all

## 1.11

Based on upstream DFRoot 4.1 (upstream 3.0 - 4.1 merged into this fork).

### Engine - upstream DFRoot 4.0 merged
- OPPO/OnePlus bypasses added to the kernel module
- the OPPO security modules (`oplus_secure_harden`, `oplus_security_keventupload`,
  `oplus_security_guard`) are `rmmod`-ed before the bootstrap handoff
- unneeded kprobes removed from the module
- upstream v4.0 release work: compile cleanup, minified release build, smaller APK
### Engine - upstream DFRoot 4.1 merged
- soft reboot now works with every KernelSU derivative. `dfroot.ko` keeps its kprobes in static
  globals and gains a real `module_exit`, so the bootstrap can `rmmod dfroot` once late-load is
  done instead of the module self-unloading by failing its own init; the ksud `soft-reboot` is
  execed in the `u:r:ksu:s0` context only after the late-load process has exited
- the manager picker lists only apps that actually ship `libksud.so` - this fork already did that,
  so the behaviour is unchanged
- the eight embedded kernel modules were rebuilt from the 4.1 `lkm/dfroot.c` (one per KMI, built by
  this repo's CI), so the shipped modules match the marker table the app reads

### DirtyFrag
- Every run log starts with a device banner - manufacturer, model, Android version, security patch
  level and kernel version - so a pasted log can be triaged without asking follow-up questions
- The log header is a plain "SYSTEM" line instead of a firmware build token
- The launcher icon is a vector (adaptive foreground, background and monochrome) instead of five
  PNG densities: the APK is 2.24 MB instead of 2.91 MB
- The progress bar is strictly linear: the run bar reaches 100% when the module is in, and only
  then does the verification bar start moving
- Build moved to AGP 9.4.0 with compile/target SDK 37
- BakaSU is listed as a manager for non-Samsung devices

### Samsung devices: which manager to install
Samsung firmware enforces its own KDP/DEFEX credential handling, so a stock KernelSU build cannot
take root there. Use diabl0w's Samsung build of KernelSU:
**https://github.com/diabl0w/KernelSU/releases/tag/samsung-v1.0**
Install it, pick it in DirtyFrag, and turn on Auto reboot if you want the soft reboot.

### Not in this release: the BakaSU manager
During this cycle the Samsung KDP/DEFEX handling was ported into BakaSU (ex-ReSukiSU) so that
Samsung devices could use it as the manager. The port does not work yet: on the test device
(SM-S931B) the device breaks right after the grant, and a control build with the port compiled out
fails the same way, so the fault is not the port itself. It is not part of 1.11 and will be merged
later once it is fixed. Until then Samsung devices must use the diabl0w KernelSU build linked
above.

## 1.10

Based on upstream DFRoot 3.3 (upstream 3.0 - 3.3 merged into this fork).

### Engine
- The exploit is no longer a JNI library: it runs as a staged executable and hands off to a
  bootstrap binary. The bootstrap reads the app's device-protected settings, adopts the zygote
  environment, sets partitions read-only, optionally disables all modules, and only then starts the
  SU daemon
- Runtime kallsyms resolution of `kern_path`, `invalidate_inode_pages2` and `path_put`, which fixes
  namespace violations on some Android 13 kernels
- `__nocfi` annotations on the kernel module - the upstream issue #68 class of crashes on kernels
  with control-flow integrity
- libc++ restore-ordering fix
- `ksud` is staged from the selected SU manager instead of being bundled with the app. The APK is
  2.9 MB instead of 6.5 MB

### DirtyFrag
- Pick your SU manager inside the app; Run stays disabled until one is selected
- KernelSU Modules and soft reboot now work without root
- Autorun keeps its Expert-mode gate and its failed-run interlock
- SU-manager launcher button: a circle while a run is in flight, opening into a "Manager" pill once
  root is verified
- Save the log to Downloads from the circle beside the run pill, available after any finished run
- Neutral grey press highlights throughout, and the Material purple tints are gone - including the
  purple flash for a moment on cold start
- The eight prebuilt kernel modules are committed so that a clone of this repository can build

## 1.08
- KernelSU Modules toggle
- Clearer status text and a refresh when returning to the app

## Earlier
See the release notes on the releases page.
