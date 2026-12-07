#!/usr/bin/env python3
"""Rewrite the ``vermagic=`` line inside a kernel module's .modinfo section.

Why this exists
---------------
check_modinfo() -> same_magic() does not compare the whole vermagic string when
the module carries a __versions section: it compares only the part after the
first space, i.e. the flag block

    SMP preempt mod_unload modversions aarch64

Vendor trees extend that block through MODULE_ARCH_VERMAGIC, so a module built
from the generic GKI DDK image is rejected on a vivo kernel with

    dfroot: version magic '... modversions aarch64' should be
            '... modversions vivo aarch64'

No DDK image can emit the vendor token, so it is written into .modinfo after the
build.  The replacement line is longer than the original, so an in-place
overwrite would eat the following entry (``name=dfroot``).  Instead the rebuilt
blob is appended to the file and the .modinfo section header is re-pointed at
it: nothing else in the object moves, every other section offset, symbol and
relocation stays valid, and the kernel reads sections through the header table.

Everything else (.text, .init.text, .exit.text, .data, .rodata, __versions) is
verified byte-identical afterwards.

Usage
-----
    python3 tools/patch_vermagic.py <ko> <vermagic>
    python3 tools/patch_vermagic.py --all-vendor <ko-dir>
"""

import hashlib
import os
import struct
import sys

SHDR = "<IIQQQQIIQQ"
SHDR_SIZE = struct.calcsize(SHDR)

# Sections whose bytes must survive the rewrite untouched.
PRESERVED = (".text", ".init.text", ".exit.text", ".data", ".rodata", "__versions")

# Slots whose module must carry a vendor vermagic.  The release part before the
# first space is ignored by same_magic() (it only has to look plausible), the
# flag block is what actually has to match the device kernel.
VENDOR_SLOTS = {
    "vivo-5.10": "5.10.246-gki-g8c3d0d7851ff SMP preempt mod_unload modversions vivo aarch64",
    "vivo-5.10-233": "5.10.245 SMP preempt mod_unload modversions vivo aarch64",
}


def read_sections(blob):
    """Return (shoff, shentsize, {name: [index, offset, size, align]})."""
    if blob[:4] != b"\x7fELF" or blob[4] != 2 or blob[5] != 1:
        raise SystemExit("error: not a 64-bit little-endian ELF")
    e_type, = struct.unpack_from("<H", blob, 16)
    if e_type != 1:
        raise SystemExit("error: not a relocatable object (e_type=%d)" % e_type)
    e_shoff, = struct.unpack_from("<Q", blob, 40)
    _, _, _, e_shentsize, e_shnum, e_shstrndx = struct.unpack_from("<HHHHHH", blob, 52)
    if not e_shoff or not e_shnum or e_shentsize != SHDR_SIZE:
        raise SystemExit("error: unusable section table")
    if e_shoff + e_shnum * SHDR_SIZE > len(blob):
        raise SystemExit("error: truncated section table")
    shdrs = [list(struct.unpack_from(SHDR, blob, e_shoff + i * SHDR_SIZE))
             for i in range(e_shnum)]
    stroff, strsize = shdrs[e_shstrndx][4], shdrs[e_shstrndx][5]
    if stroff + strsize > len(blob):
        raise SystemExit("error: truncated section name table")
    strtab = blob[stroff:stroff + strsize]

    secs = {}
    for i, sh in enumerate(shdrs):
        name = strtab[sh[0]:].split(b"\0", 1)[0].decode("utf-8", "replace")
        if name:
            secs[name] = [i, sh[4], sh[5], sh[8]]
    return e_shoff, e_shentsize, secs


def digest(blob, secs):
    out = {}
    for name in PRESERVED:
        if name in secs:
            _, off, size, _ = secs[name]
            out[name] = hashlib.sha256(blob[off:off + size]).hexdigest()
    return out


def split_modinfo(data):
    return [chunk for chunk in data.split(b"\0") if chunk]


def patch(ko_path, want, quiet=False):
    want = want.strip()
    if not want or " " not in want:
        raise SystemExit("error: vermagic must be the full line, flags included")
    if not os.path.isfile(ko_path):
        raise SystemExit("error: %s: no such file" % ko_path)

    with open(ko_path, "rb") as fh:
        blob = fh.read()

    e_shoff, e_shentsize, secs = read_sections(blob)
    if ".modinfo" not in secs:
        raise SystemExit("error: %s: no .modinfo section" % ko_path)
    if "__versions" not in secs:
        # same_magic() only skips the release prefix when the section exists
        raise SystemExit("error: %s: no __versions section, refusing to guess" % ko_path)

    before = digest(blob, secs)
    _, off, size, _ = secs[".modinfo"]
    entries = split_modinfo(blob[off:off + size])

    current = None
    hits = 0
    for i, entry in enumerate(entries):
        if entry.startswith(b"vermagic="):
            current = entry[len(b"vermagic="):].decode("utf-8", "replace")
            entries[i] = b"vermagic=" + want.encode()
            hits += 1
    if hits != 1:
        raise SystemExit("error: %s: expected exactly one vermagic entry, found %d"
                         % (ko_path, hits))
    if current == want:
        print("vermagic: %s already %r" % (os.path.basename(ko_path), want))
        return 0

    new_data = b"".join(entry + b"\0" for entry in entries)
    align = max(1, secs[".modinfo"][3] or 1)
    new_off = (len(blob) + align - 1) // align * align
    out = bytearray(blob)
    out.extend(b"\0" * (new_off - len(blob)))
    out.extend(new_data)

    idx = secs[".modinfo"][0]
    # section header: name/type/flags/addr/offset/size -> offset and size live at +24
    struct.pack_into("<QQ", out, e_shoff + idx * e_shentsize + 24, new_off, len(new_data))

    tmp = ko_path + ".vmtmp"
    with open(tmp, "wb") as fh:
        fh.write(out)
    os.replace(tmp, ko_path)

    with open(ko_path, "rb") as fh:
        blob2 = fh.read()
    _, _, secs2 = read_sections(blob2)
    after = digest(blob2, secs2)
    for name in PRESERVED:
        if name in before and before[name] != after.get(name):
            raise SystemExit("error: %s changed while patching vermagic" % name)
    for name in (".modinfo", "__versions", ".symtab", ".gnu.linkonce.this_module"):
        if name not in secs2:
            raise SystemExit("error: %s lost while patching vermagic" % name)

    off2, size2 = secs2[".modinfo"][1], secs2[".modinfo"][2]
    got = [e[len(b"vermagic="):].decode("utf-8", "replace")
           for e in split_modinfo(blob2[off2:off2 + size2])
           if e.startswith(b"vermagic=")]
    if got != [want]:
        raise SystemExit("error: vermagic verification failed: %r" % got)

    if not quiet:
        print("vermagic: %s" % os.path.basename(ko_path))
        print("  old: %r" % current)
        print("  new: %r  (%+d bytes)" % (want, len(blob2) - len(blob)))
    return 0


def all_vendor(ko_dir):
    if not os.path.isdir(ko_dir):
        raise SystemExit("error: %s: no such directory" % ko_dir)
    done = 0
    for slot, vermagic in VENDOR_SLOTS.items():
        ko = os.path.join(ko_dir, "dfroot-%s.ko" % slot)
        if not os.path.isfile(ko):
            print("vermagic: %s missing, skipped" % os.path.basename(ko))
            continue
        patch(ko, vermagic)
        done += 1
    if not done:
        raise SystemExit("error: no vendor module found in %s" % ko_dir)
    return 0


def main(argv):
    if len(argv) == 3 and argv[1] == "--all-vendor":
        return all_vendor(argv[2])
    if len(argv) == 3:
        return patch(argv[1], argv[2])
    raise SystemExit("usage: patch_vermagic.py <ko> <vermagic>\n"
                     "       patch_vermagic.py --all-vendor <ko-dir>")


if __name__ == "__main__":
    sys.exit(main(sys.argv))
