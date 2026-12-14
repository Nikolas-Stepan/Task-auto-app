"""Check 16 KiB ELF load segments in an Android APK or AAB."""

import argparse
import struct
import zipfile


def check_elf(blob):
    if blob[:4] != b"\x7fELF" or blob[4:6] != b"\x02\x01":
        raise ValueError("expected a 64-bit little-endian ELF")
    program_headers = struct.unpack_from("<Q", blob, 32)[0]
    entry_size, count = struct.unpack_from("<HH", blob, 54)
    alignments = []
    for index in range(count):
        fields = struct.unpack_from("<IIQQQQQQ", blob, program_headers + index * entry_size)
        if fields[0] == 1:  # PT_LOAD
            offset, virtual_address, alignment = fields[2], fields[3], fields[7]
            if alignment < 16_384 or (offset - virtual_address) % 16_384 != 0:
                raise ValueError(f"misaligned segment at file offset {offset:#x}, p_align={alignment:#x}")
            alignments.append(alignment)
    if not alignments:
        raise ValueError("no load segments")
    return min(alignments)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive")
    with zipfile.ZipFile(parser.parse_args().archive) as archive:
        names = [name for name in archive.namelist() if name.endswith(".so") and "/lib/" in "/" + name]
        if not names:
            raise SystemExit("Archive contains no native libraries")
        for name in names:
            try:
                alignment = check_elf(archive.read(name))
            except (ValueError, struct.error) as error:
                raise SystemExit(f"{name}: {error}") from error
            print(f"{name}: {alignment // 1024} KiB")


if __name__ == "__main__":
    main()
