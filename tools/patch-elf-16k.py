#!/usr/bin/env python3
"""Re-align a 64-bit shared library's PT_LOAD segments to 16 KB pages.

Android 15+ devices may use 16 KB memory pages, and Google Play requires 64-bit
native code to be 16 KB aligned (hard requirement for updates from 2027-02-01).

The Termux `libtermux.so` shipped in the JitPack AAR is linked with the default
4 KB maximum page size, so its second PT_LOAD segment has
`p_vaddr - p_offset == 0x1000`. Simply raising `p_align` would make the segment
unmappable on a 16 KB device, so this script inserts padding in the file so that
each segment satisfies `p_vaddr % page == p_offset % page`, then raises
`p_align` to 0x4000 and fixes up every file offset that moved.

Usage: patch_elf_16k.py <in.so> <out.so>
"""

import struct
import sys

PAGE = 0x4000
PT_LOAD = 1
PT_SHT = 11  # not a real type; placeholder
SHT_SIZE = 64


def main(src: str, dst: str) -> None:
    data = bytearray(open(src, "rb").read())
    assert data[:4] == b"\x7fELF", "not an ELF file"
    is64 = data[4] == 2
    assert is64, "only 64-bit ELF is handled"
    assert data[5] == 1, "little endian only"

    e_phoff = struct.unpack_from("<Q", data, 0x20)[0]
    e_shoff = struct.unpack_from("<Q", data, 0x28)[0]
    e_phentsize = struct.unpack_from("<H", data, 0x36)[0]
    e_phnum = struct.unpack_from("<H", data, 0x38)[0]
    e_shentsize = struct.unpack_from("<H", data, 0x3A)[0]
    e_shnum = struct.unpack_from("<H", data, 0x3C)[0]

    loads = []
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        p_type = struct.unpack_from("<I", data, off)[0]
        if p_type == PT_LOAD:
            p_offset = struct.unpack_from("<Q", data, off + 0x08)[0]
            p_vaddr = struct.unpack_from("<Q", data, off + 0x10)[0]
            loads.append((i, p_offset, p_vaddr))

    inserts = []  # (file offset, number of bytes)
    for idx, (i, p_offset, p_vaddr) in enumerate(loads):
        if idx == 0:
            continue
        want = (p_vaddr - p_offset) % PAGE
        if want:
            # Insert `want` bytes just before this segment so that its file
            # offset becomes congruent with p_vaddr modulo PAGE.
            inserts.append((p_offset, want))

    if not inserts:
        print("already 16 KB congruent; only raising p_align")
    for pos, pad in sorted(inserts):
        data[pos:pos] = b"\x00" * pad
        print(f"inserted {pad:#x} bytes at file offset {pos:#x}")

    # Every offset at or after an insertion point moved by the inserted size.
    def shifted(offset: int) -> int:
        return offset + sum(pad for pos, pad in inserts if offset >= pos)

    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        p_type = struct.unpack_from("<I", data, off)[0]
        if p_type in (0, 4, 6, 7):  # NULL, NOTE, PHDR, TLS do not use p_offset
            continue
        p_offset = struct.unpack_from("<Q", data, off + 0x08)[0]
        struct.pack_into("<Q", data, off + 0x08, shifted(p_offset))
        if p_type == PT_LOAD:
            struct.pack_into("<Q", data, off + 0x30, PAGE)  # p_align

    if e_shoff:
        new_shoff = shifted(e_shoff)
        struct.pack_into("<Q", data, 0x28, new_shoff)
        for i in range(e_shnum):
            off = new_shoff + i * e_shentsize
            sh_offset = struct.unpack_from("<Q", data, off + 0x18)[0]
            if sh_offset:
                struct.pack_into("<Q", data, off + 0x18, shifted(sh_offset))

    open(dst, "wb").write(data)
    print(f"wrote {dst}")

    # Report
    chk = open(dst, "rb").read()
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        if struct.unpack_from("<I", chk, off)[0] != PT_LOAD:
            continue
        p_offset = struct.unpack_from("<Q", chk, off + 0x08)[0]
        p_vaddr = struct.unpack_from("<Q", chk, off + 0x10)[0]
        p_align = struct.unpack_from("<Q", chk, off + 0x30)[0]
        ok = (p_vaddr - p_offset) % p_align == 0
        print(f"LOAD off={p_offset:#x} vaddr={p_vaddr:#x} align={p_align:#x} congruent={ok}")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
