#!/usr/bin/env python3
"""Makes the FLAC fixtures of the software decoder test (multiroom/src/test/resources/flac/*.flac).

The encoder is ffmpeg's (libavcodec flac), an implementation independent of the decoder under test and of the hub's Java encoder. The signals are made
here from fixed seeds, so the files can be made again. A FLAC file carries the MD5 of its samples in STREAMINFO; the test decodes the frames and compares
that MD5, so no second file with the expected samples is needed. The script checks ffmpeg's own decoder against the same MD5 before it keeps a file.

Run: python3 make_fixtures.py [output directory]   (needs ffmpeg 5 or later)
"""
import hashlib, math, os, struct, subprocess, sys, tempfile

OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'resources', 'flac')


class Lcg:
    def __init__(self, seed):
        self.s = seed & 0xffffffff

    def next(self):  # uniform in [-1, 1)
        self.s = (self.s * 1664525 + 1013904223) & 0xffffffff
        return (self.s >> 8) / float(1 << 23) - 1.0


def signal(kind, frames, channels, seed=1):
    rnd = Lcg(seed)
    out = []
    for i in range(frames):
        row = []
        for c in range(channels):
            if kind == 'sine':
                v = 0.5 * math.sin(i * (0.031 + 0.017 * c)) + 0.25 * math.sin(i * (0.0071 + 0.003 * c))
            elif kind == 'mixed':  # music-like: tones and a little noise
                v = 0.4 * math.sin(i * (0.05 + 0.011 * c)) + 0.2 * math.sin(i * 0.173) + 0.02 * rnd.next()
            elif kind == 'noise':
                v = 0.95 * rnd.next()
            elif kind == 'silence':
                v = 0.0
            elif kind == 'square':  # full scale, with spikes that stress the overflow of the predictors
                v = 1.0 if (i // 37) % 2 == 0 else -1.0
                if i % 211 == 0:
                    v = -v
            elif kind == 'impulse':
                v = 1.0 if i % 301 == 7 else 0.0
            elif kind == 'correlated':  # the second channel follows the first: the side channel is small
                base = 0.5 * math.sin(i * 0.043) + 0.2 * math.sin(i * 0.11)
                v = base + (0.01 * math.sin(i * 0.5) if c else 0.0)
            elif kind == 'leftonly':  # side == left: the channels differ a lot, one is silent
                v = 0.5 * math.sin(i * 0.043) if c == 0 else 0.001 * rnd.next()
            else:
                raise ValueError(kind)
            row.append(v)
        out.append(row)
    return out


def quantise(rows, bits, wasted=0):
    top = (1 << (bits - 1)) - 1
    bottom = -(1 << (bits - 1))
    res = []
    for row in rows:
        r = []
        for v in row:
            q = int(round(v * top))
            q = max(bottom, min(top, q))
            if wasted:
                q = (q >> wasted) << wasted
            r.append(q)
        res.append(r)
    return res


def raw(samples, bits):
    b = bytearray()
    for row in samples:
        for q in row:
            if bits == 16:
                b += struct.pack('<h', q)
            else:
                b += struct.pack('<i', q << 8)  # 24 bit, left aligned in 32
    return bytes(b)


def streaminfo(path):
    d = open(path, 'rb').read()
    assert d[:4] == b'fLaC'
    si = d[8:42]
    packed = int.from_bytes(si[10:18], 'big')
    return {'rate': packed >> 44, 'channels': ((packed >> 41) & 7) + 1, 'bits': ((packed >> 36) & 31) + 1, 'samples': packed & 0xfffffffff, 'md5': si[18:34].hex()}


def strip_padding(path):
    """ffmpeg adds a padding block of 8 KB; drop every block but STREAMINFO (set its last flag) so the fixtures stay small."""
    d = open(path, 'rb').read()
    pos, blocks, last = 4, [], False
    while not last:
        flags = d[pos]
        length = int.from_bytes(d[pos + 1:pos + 4], 'big')
        blocks.append((flags & 0x7f, d[pos + 4:pos + 4 + length]))
        last = bool(flags & 0x80)
        pos += 4 + length
    assert blocks[0][0] == 0
    open(path, 'wb').write(b'fLaC' + bytes([0x80]) + len(blocks[0][1]).to_bytes(3, 'big') + blocks[0][1] + d[pos:])


def make(name, kind, rate, channels, bits, frames, flac_opts=(), wasted=0, seed=1, keep_blocks=False):
    samples = quantise(signal(kind, frames, channels, seed), bits, wasted)
    with tempfile.TemporaryDirectory() as tmp:
        rawfile = os.path.join(tmp, 'in.raw')
        open(rawfile, 'wb').write(raw(samples, bits))
        out = os.path.join(OUT, name + '.flac')
        fmt = 's16le' if bits == 16 else 's32le'
        cmd = ['ffmpeg', '-v', 'error', '-y', '-f', fmt, '-ar', str(rate), '-ac', str(channels), '-i', rawfile, '-map_metadata', '-1', '-fflags', '+bitexact',
               '-flags:a', '+bitexact', '-c:a', 'flac'] + (['-sample_fmt', 's32'] if bits == 24 else []) + list(flac_opts) + [out]
        subprocess.run(cmd, check=True)
        if not keep_blocks:
            strip_padding(out)
        info = streaminfo(out)
        assert (info['rate'], info['channels'], info['bits'], info['samples']) == (rate, channels, bits, frames), (name, info)
        # the md5 of STREAMINFO is over the samples at their own width, little endian, interleaved
        native = bytearray()
        for row in samples:
            for q in row:
                native += struct.pack('<h', q) if bits == 16 else struct.pack('<i', q)[:3]
        assert hashlib.md5(bytes(native)).hexdigest() == info['md5'], (name, 'streaminfo md5 differs from the source')
        dec = subprocess.run(['ffmpeg', '-v', 'error', '-i', out, '-f', 's16le' if bits == 16 else 's24le', '-'], check=True, capture_output=True).stdout
        assert hashlib.md5(dec).hexdigest() == info['md5'], (name, 'ffmpeg does not decode its own file')
        print('%-28s %7d bytes  %s' % (name, os.path.getsize(out), info))


os.makedirs(OUT, exist_ok=True)
N = 3000
# the signal types at the common formats, default and extreme compression levels
make('s16_44k_sine_c5', 'sine', 44100, 2, 16, N, ['-compression_level', '5'], keep_blocks=True)  # keeps the padding block: a header of two blocks
make('s16_48k_mixed_c8', 'mixed', 48000, 2, 16, N, ['-compression_level', '8'])
make('s16_48k_mixed_c0', 'mixed', 48000, 2, 16, N, ['-compression_level', '0'])
make('s16_48k_mixed_c12', 'mixed', 48000, 2, 16, N, ['-compression_level', '12'])
make('s16_48k_noise_c5', 'noise', 48000, 2, 16, N, ['-compression_level', '5'])
make('s16_48k_square_c8', 'square', 48000, 2, 16, N, ['-compression_level', '8'])
make('s16_48k_square_c0', 'square', 48000, 2, 16, N, ['-compression_level', '0'])
make('s16_48k_silence', 'silence', 48000, 2, 16, N)
make('s16_48k_impulse', 'impulse', 48000, 2, 16, N, ['-compression_level', '8'])
make('s16_48k_wasted3', 'mixed', 48000, 2, 16, N, ['-compression_level', '8'], wasted=3)
make('s16_48k_wasted9', 'sine', 48000, 2, 16, N, ['-compression_level', '5'], wasted=9)
# stereo decorrelation, every assignment
make('s16_48k_indep', 'correlated', 48000, 2, 16, N, ['-ch_mode', '0'])
make('s16_48k_left_side', 'correlated', 48000, 2, 16, N, ['-ch_mode', '1'])
make('s16_48k_right_side', 'correlated', 48000, 2, 16, N, ['-ch_mode', '2'])
make('s16_48k_mid_side', 'correlated', 48000, 2, 16, N, ['-ch_mode', '3'])
make('s16_48k_leftonly_left_side', 'leftonly', 48000, 2, 16, N, ['-ch_mode', '1'])
make('s16_48k_square_mid_side', 'square', 48000, 2, 16, N, ['-ch_mode', '3'])
make('s16_48k_noise_mid_side', 'noise', 48000, 2, 16, N, ['-ch_mode', '3'])
# channel counts
make('m16_8k_mixed', 'mixed', 8000, 1, 16, N)
make('m16_44k_sine', 'sine', 44100, 1, 16, N, ['-compression_level', '8'])
make('c3_16_48k_mixed', 'mixed', 48000, 3, 16, N)
make('c4_16_48k_mixed', 'mixed', 48000, 4, 16, N)
make('c6_16_48k_mixed', 'mixed', 48000, 6, 16, N)
make('c8_16_48k_mixed', 'mixed', 48000, 8, 16, N)
# 24 bit
make('s24_96k_mixed_c5', 'mixed', 96000, 2, 24, N, ['-compression_level', '5'])
make('s24_48k_mixed_c8', 'mixed', 48000, 2, 24, N, ['-compression_level', '8'])
make('s24_48k_noise', 'noise', 48000, 2, 24, N)
make('s24_48k_square_c8', 'square', 48000, 2, 24, N, ['-compression_level', '8'])
make('s24_48k_wasted4', 'mixed', 48000, 2, 24, N, wasted=4)
make('s24_48k_mid_side', 'correlated', 48000, 2, 24, N, ['-ch_mode', '3'])
make('m24_44k_sine', 'sine', 44100, 1, 24, N)
# block sizes (the codes of the header: 192, 576 ... 4608, 256 ... 32768, the uncommon 8 bit and 16 bit sizes)
for bs in (16, 100, 192, 256, 576, 1152, 2304, 4608, 5000):
    make('s16_48k_mixed_bs%d' % bs, 'mixed', 48000, 2, 16, max(N, 2 * bs + 37), ['-frame_size', str(bs)])
# the larger block sizes (codes 12 to 15 and the 16 bit size) at a quiet signal: two frames and a short last one
for bs in (8192, 16384, 32768):
    make('s16_48k_silence_bs%d' % bs, 'silence', 48000, 2, 16, 2 * bs + 37, ['-frame_size', str(bs)])
make('m16_48k_silence_bs65535', 'silence', 48000, 1, 16, 65535 + 100, ['-frame_size', '65535'])
# sample rates of the header codes and the uncommon ones
for rate in (8000, 16000, 22050, 24000, 32000, 88200, 176400, 192000, 12345, 11000):
    make('m16_%d_mixed' % rate, 'mixed', rate, 1, 16, 1500)
# predictor and Rice settings of the encoder
make('s16_48k_prec4', 'mixed', 48000, 2, 16, N, ['-lpc_coeff_precision', '4'])
make('s16_48k_prec15_cholesky', 'mixed', 48000, 2, 16, N, ['-lpc_type', '3', '-compression_level', '8'])
make('s16_48k_levinson', 'mixed', 48000, 2, 16, N, ['-lpc_type', '2'])
make('s16_48k_fixed_only', 'mixed', 48000, 2, 16, N, ['-lpc_type', '1'])
make('s16_48k_part0', 'mixed', 48000, 2, 16, N, ['-max_partition_order', '0'])
make('s16_48k_part8', 'mixed', 48000, 2, 16, N, ['-min_partition_order', '8', '-max_partition_order', '8', '-frame_size', '4608'])
make('s16_48k_exact_rice', 'mixed', 48000, 2, 16, N, ['-exact_rice_parameters', '1', '-multi_dim_quant', '1'])
make('s16_48k_search', 'mixed', 48000, 2, 16, N, ['-prediction_order_method', '4', '-compression_level', '8'])
