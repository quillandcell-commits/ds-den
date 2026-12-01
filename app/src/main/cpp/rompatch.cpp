// DS Den: ROM-hack patch support (IPS, UPS, BPS and xdelta/VCDIFF).
// Patches are applied in memory when a game starts; the original file is never changed.
// Copyright (C) 2026 Quill and Cell LLC. Licensed under GPLv3 (see LICENSE).

#include "rompatch.h"

#include <zlib.h>

#include <cstdint>
#include <cstdio>
#include <cstring>

namespace dsden {
namespace {

bool ReadWhole(const std::string& path, std::vector<uint8_t>& out) {
    FILE* f = fopen(path.c_str(), "rb");
    if (!f) return false;
    fseeko(f, 0, SEEK_END);
    off_t len = ftello(f);
    fseeko(f, 0, SEEK_SET);
    if (len <= 0) { fclose(f); return false; }
    out.resize((size_t)len);
    bool ok = fread(out.data(), 1, out.size(), f) == out.size();
    fclose(f);
    return ok;
}

uint32_t Crc32(const uint8_t* data, size_t len) {
    uLong c = crc32(0L, Z_NULL, 0);
    // zlib's crc32 takes a uInt length; feed big buffers in chunks.
    while (len > 0) {
        uInt n = (uInt)(len > 0x40000000 ? 0x40000000 : len);
        c = crc32(c, data, n);
        data += n;
        len -= n;
    }
    return (uint32_t)c;
}

// True if [start, start + len) lies inside [0, limit), with no chance of the sum wrapping
// around (a broken or hostile patch can contain huge numbers).
inline bool Fits(uint64_t start, uint64_t len, uint64_t limit) {
    return start <= limit && len <= limit - start;
}

// Largest ROM a patch may produce (1 GB), counted across the whole patch.
constexpr uint64_t MAX_OUT = 0x40000000;

uint32_t Le32(const uint8_t* p) { return p[0] | (p[1] << 8) | (p[2] << 16) | ((uint32_t)p[3] << 24); }

// ---------------- IPS ----------------

PatchResult ApplyIps(const std::vector<uint8_t>& p, std::vector<uint8_t>& rom) {
    size_t i = 5; // after "PATCH"
    while (true) {
        if (i + 3 > p.size()) return PatchResult::BadFormat;
        if (memcmp(&p[i], "EOF", 3) == 0) {
            i += 3;
            // Optional truncation extension.
            if (i + 3 <= p.size()) {
                uint32_t trunc = (p[i] << 16) | (p[i + 1] << 8) | p[i + 2];
                if (trunc > 0) rom.resize(trunc);
            }
            return PatchResult::Ok;
        }
        if (i + 5 > p.size()) return PatchResult::BadFormat;
        uint32_t off = (p[i] << 16) | (p[i + 1] << 8) | p[i + 2];
        uint32_t size = (p[i + 3] << 8) | p[i + 4];
        i += 5;
        if (size == 0) { // run-length record
            if (i + 3 > p.size()) return PatchResult::BadFormat;
            uint32_t run = (p[i] << 8) | p[i + 1];
            uint8_t val = p[i + 2];
            i += 3;
            if (off + run > rom.size()) rom.resize(off + run, 0);
            memset(&rom[off], val, run);
        } else {
            if (i + size > p.size()) return PatchResult::BadFormat;
            if (off + size > rom.size()) rom.resize(off + size, 0);
            memcpy(&rom[off], &p[i], size);
            i += size;
        }
    }
}

// ---------------- UPS / BPS ----------------

bool ReadVlv(const std::vector<uint8_t>& p, size_t& i, size_t end, uint64_t& out) {
    uint64_t data = 0, shift = 1;
    while (true) {
        if (i >= end) return false;
        uint8_t x = p[i++];
        data += (uint64_t)(x & 0x7F) * shift;
        if (x & 0x80) break;
        shift <<= 7;
        data += shift;
        if (shift > (1ULL << 56)) return false;
    }
    out = data;
    return true;
}

PatchResult ApplyUps(const std::vector<uint8_t>& p, std::vector<uint8_t>& rom) {
    if (p.size() < 4 + 12) return PatchResult::BadFormat;
    const size_t end = p.size() - 12;
    if (Crc32(p.data(), p.size() - 4) != Le32(&p[p.size() - 4])) return PatchResult::BadFormat;

    size_t i = 4;
    uint64_t inSize, outSize;
    if (!ReadVlv(p, i, end, inSize) || !ReadVlv(p, i, end, outSize)) return PatchResult::BadFormat;
    const uint32_t srcCrc = Le32(&p[end]);
    const uint32_t dstCrc = Le32(&p[end + 4]);

    // UPS works in both directions; accept either the source or the target as input.
    const uint32_t romCrc = Crc32(rom.data(), rom.size());
    uint64_t newSize;
    uint32_t expectCrc;
    if (rom.size() == inSize && romCrc == srcCrc) { newSize = outSize; expectCrc = dstCrc; }
    else if (rom.size() == outSize && romCrc == dstCrc) { newSize = inSize; expectCrc = srcCrc; }
    else return PatchResult::WrongSource;
    if (newSize > 0x40000000) return PatchResult::BadFormat;

    std::vector<uint8_t> out(rom);
    out.resize((size_t)newSize, 0);
    uint64_t pos = 0;
    while (i < end) {
        uint64_t skip;
        if (!ReadVlv(p, i, end, skip)) return PatchResult::BadFormat;
        pos += skip;
        while (true) {
            if (i >= end) return PatchResult::BadFormat;
            uint8_t x = p[i++];
            if (pos < out.size()) out[pos] ^= x;
            pos++;
            if (x == 0) break;
        }
    }
    if (Crc32(out.data(), out.size()) != expectCrc) return PatchResult::BadFormat;
    rom.swap(out);
    return PatchResult::Ok;
}

PatchResult ApplyBps(const std::vector<uint8_t>& p, std::vector<uint8_t>& rom) {
    if (p.size() < 4 + 12) return PatchResult::BadFormat;
    const size_t end = p.size() - 12;
    if (Crc32(p.data(), p.size() - 4) != Le32(&p[p.size() - 4])) return PatchResult::BadFormat;
    if (Crc32(rom.data(), rom.size()) != Le32(&p[end])) return PatchResult::WrongSource;

    size_t i = 4;
    uint64_t srcSize, dstSize, metaSize;
    if (!ReadVlv(p, i, end, srcSize) || !ReadVlv(p, i, end, dstSize) || !ReadVlv(p, i, end, metaSize))
        return PatchResult::BadFormat;
    if (srcSize != rom.size()) return PatchResult::WrongSource;
    if (dstSize > MAX_OUT || !Fits(i, metaSize, end)) return PatchResult::BadFormat;
    i += (size_t)metaSize;

    std::vector<uint8_t> out((size_t)dstSize);
    uint64_t outOff = 0, srcRel = 0, dstRel = 0;
    while (i < end) {
        uint64_t data;
        if (!ReadVlv(p, i, end, data)) return PatchResult::BadFormat;
        const uint64_t cmd = data & 3;
        const uint64_t len = (data >> 2) + 1;
        if (!Fits(outOff, len, out.size())) return PatchResult::BadFormat;
        switch (cmd) {
            case 0: // SourceRead
                if (!Fits(outOff, len, rom.size())) return PatchResult::BadFormat;
                memcpy(&out[outOff], &rom[outOff], (size_t)len);
                outOff += len;
                break;
            case 1: // TargetRead
                if (!Fits(i, len, end)) return PatchResult::BadFormat;
                memcpy(&out[outOff], &p[i], (size_t)len);
                i += len;
                outOff += len;
                break;
            case 2: { // SourceCopy
                uint64_t d;
                if (!ReadVlv(p, i, end, d)) return PatchResult::BadFormat;
                srcRel += (d & 1) ? -(int64_t)(d >> 1) : (int64_t)(d >> 1);
                if (!Fits(srcRel, len, rom.size())) return PatchResult::BadFormat;
                memcpy(&out[outOff], &rom[srcRel], (size_t)len);
                srcRel += len;
                outOff += len;
                break;
            }
            default: { // TargetCopy (may overlap: copy byte by byte)
                uint64_t d;
                if (!ReadVlv(p, i, end, d)) return PatchResult::BadFormat;
                dstRel += (d & 1) ? -(int64_t)(d >> 1) : (int64_t)(d >> 1);
                if (dstRel >= outOff) return PatchResult::BadFormat;
                for (uint64_t k = 0; k < len; k++) out[outOff++] = out[dstRel++];
                break;
            }
        }
    }
    if (outOff != out.size()) return PatchResult::BadFormat;
    if (Crc32(out.data(), out.size()) != Le32(&p[end + 4])) return PatchResult::BadFormat;
    rom.swap(out);
    return PatchResult::Ok;
}

// ---------------- xdelta3 / VCDIFF (RFC 3284) ----------------

enum { V_NOOP = 0, V_ADD = 1, V_RUN = 2, V_COPY = 3 };

struct CodeEntry { uint8_t inst1, size1, mode1, inst2, size2, mode2; };

void BuildDefaultCodeTable(CodeEntry t[256]) {
    int n = 0;
    t[n++] = {V_RUN, 0, 0, V_NOOP, 0, 0};
    t[n++] = {V_ADD, 0, 0, V_NOOP, 0, 0};
    for (int s = 1; s <= 17; s++) t[n++] = {V_ADD, (uint8_t)s, 0, V_NOOP, 0, 0};
    for (int m = 0; m <= 8; m++) {
        t[n++] = {V_COPY, 0, (uint8_t)m, V_NOOP, 0, 0};
        for (int s = 4; s <= 18; s++) t[n++] = {V_COPY, (uint8_t)s, (uint8_t)m, V_NOOP, 0, 0};
    }
    for (int m = 0; m <= 5; m++)
        for (int a = 1; a <= 4; a++)
            for (int c = 4; c <= 6; c++) t[n++] = {V_ADD, (uint8_t)a, 0, V_COPY, (uint8_t)c, (uint8_t)m};
    for (int m = 6; m <= 8; m++)
        for (int a = 1; a <= 4; a++) t[n++] = {V_ADD, (uint8_t)a, 0, V_COPY, 4, (uint8_t)m};
    for (int m = 0; m <= 8; m++) t[n++] = {V_COPY, 4, (uint8_t)m, V_ADD, 1, 0};
}

struct Reader {
    const uint8_t* p;
    size_t pos, end;
    bool ok = true;
    uint8_t Byte() {
        if (pos >= end) { ok = false; return 0; }
        return p[pos++];
    }
    uint64_t Int() { // big-endian base-128
        uint64_t v = 0;
        for (int k = 0; k < 10; k++) {
            uint8_t b = Byte();
            if (!ok) return 0;
            v = (v << 7) | (b & 0x7F);
            if (!(b & 0x80)) return v;
        }
        ok = false;
        return 0;
    }
};

PatchResult ApplyVcdiff(const std::vector<uint8_t>& patch, std::vector<uint8_t>& rom) {
    static CodeEntry table[256];
    static bool tableReady = false;
    if (!tableReady) { BuildDefaultCodeTable(table); tableReady = true; }

    Reader r{patch.data(), 4, patch.size()};
    const uint8_t hdr = r.Byte();
    if (!r.ok) return PatchResult::BadFormat;
    if (hdr & 0x01) return PatchResult::Unsupported; // secondary compression
    if (hdr & 0x02) return PatchResult::Unsupported; // custom code table
    if (hdr & 0x04) { // application header (xdelta3 stores file names here)
        uint64_t len = r.Int();
        if (!r.ok || !Fits(r.pos, len, r.end)) return PatchResult::BadFormat;
        r.pos += (size_t)len;
    }

    std::vector<uint8_t> out;
    out.reserve(rom.size());

    while (r.pos < r.end) {
        const uint8_t win = r.Byte();
        uint64_t srcLen = 0, srcPos = 0;
        const uint8_t* srcData = nullptr;
        if (win & 0x03) {
            srcLen = r.Int();
            srcPos = r.Int();
            if (!r.ok) return PatchResult::BadFormat;
            if (win & 0x01) { // VCD_SOURCE: from the original game
                if (!Fits(srcPos, srcLen, rom.size())) return PatchResult::WrongSource;
                srcData = rom.data() + srcPos;
            } else { // VCD_TARGET: from output already produced
                if (!Fits(srcPos, srcLen, out.size())) return PatchResult::BadFormat;
            }
        }
        r.Int(); // length of the delta encoding
        const uint64_t tgtLen = r.Int();
        const uint8_t deltaInd = r.Byte();
        const uint64_t dataLen = r.Int();
        const uint64_t instLen = r.Int();
        const uint64_t addrLen = r.Int();
        if (!r.ok) return PatchResult::BadFormat;
        if (deltaInd != 0) return PatchResult::Unsupported; // compressed sections
        if (win & 0x04) { // xdelta3 window checksum
            if (!Fits(r.pos, 4, r.end)) return PatchResult::BadFormat;
            r.pos += 4;
        }
        if (!Fits(r.pos, dataLen, r.end) || !Fits(r.pos + dataLen, instLen, r.end) ||
            !Fits(r.pos + dataLen + instLen, addrLen, r.end) || !Fits(out.size(), tgtLen, MAX_OUT))
            return PatchResult::BadFormat;

        Reader data{patch.data(), r.pos, (size_t)(r.pos + dataLen)};
        Reader inst{patch.data(), data.end, (size_t)(data.end + instLen)};
        Reader addr{patch.data(), inst.end, (size_t)(inst.end + addrLen)};
        r.pos = addr.end;

        // For VCD_TARGET the source segment can live inside the output we keep appending to,
        // so remember its offset rather than a pointer.
        const size_t targetSrcOff = (win & 0x02) ? (size_t)srcPos : 0;
        const size_t winStart = out.size();
        out.resize(winStart + (size_t)tgtLen);

        uint64_t near[4] = {0, 0, 0, 0};
        int nextNear = 0;
        std::vector<uint64_t> same(3 * 256, 0);
        size_t t = 0; // position within this target window

        auto doInst = [&](uint8_t type, uint64_t size, uint8_t mode) -> bool {
            if (type == V_NOOP) return true;
            if (size == 0) size = inst.Int();
            if (!inst.ok || !Fits(t, size, tgtLen)) return false;
            uint8_t* dst = out.data() + winStart;
            if (type == V_ADD) {
                if (!Fits(data.pos, size, data.end)) return false;
                memcpy(dst + t, patch.data() + data.pos, (size_t)size);
                data.pos += (size_t)size;
                t += (size_t)size;
            } else if (type == V_RUN) {
                uint8_t b = data.Byte();
                if (!data.ok) return false;
                memset(dst + t, b, (size_t)size);
                t += (size_t)size;
            } else { // COPY
                const uint64_t here = srcLen + t;
                uint64_t a;
                if (mode == 0) a = addr.Int();
                else if (mode == 1) a = here - addr.Int();
                else if (mode <= 5) {
                    const uint64_t off = addr.Int();
                    if (off > UINT64_MAX - near[mode - 2]) return false; // would wrap around
                    a = near[mode - 2] + off;
                }
                else { uint8_t b = addr.Byte(); a = same[(mode - 6) * 256 + b]; }
                if (!addr.ok || a >= here) return false;
                near[nextNear] = a;
                nextNear = (nextNear + 1) & 3;
                same[a % (3 * 256)] = a;
                for (uint64_t k = 0; k < size; k++, a++) {
                    uint8_t v;
                    if (a < srcLen) {
                        v = srcData ? srcData[a] : out[targetSrcOff + (size_t)a];
                    } else {
                        v = dst[a - srcLen];
                    }
                    dst[t++] = v;
                }
            }
            return true;
        };

        while (inst.pos < inst.end) {
            const CodeEntry& e = table[inst.Byte()];
            if (!doInst(e.inst1, e.size1, e.mode1)) return PatchResult::BadFormat;
            if (!doInst(e.inst2, e.size2, e.mode2)) return PatchResult::BadFormat;
        }
        if (t != tgtLen) return PatchResult::BadFormat;
    }
    rom.swap(out);
    return PatchResult::Ok;
}

} // namespace

PatchResult ApplyPatch(const std::string& patchPath, std::vector<uint8_t>& rom) {
    std::vector<uint8_t> p;
    if (!ReadWhole(patchPath, p)) return PatchResult::Unreadable;
    if (p.size() >= 8 && memcmp(p.data(), "PATCH", 5) == 0) return ApplyIps(p, rom);
    if (p.size() >= 4 && memcmp(p.data(), "UPS1", 4) == 0) return ApplyUps(p, rom);
    if (p.size() >= 4 && memcmp(p.data(), "BPS1", 4) == 0) return ApplyBps(p, rom);
    if (p.size() >= 5 && p[0] == 0xD6 && p[1] == 0xC3 && p[2] == 0xC4 && p[3] == 0x00) return ApplyVcdiff(p, rom);
    return PatchResult::BadFormat;
}

}
