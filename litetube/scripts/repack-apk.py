#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""APK 瘦身重打包（不改变任何功能，只换压缩与签名）：

1. Xray 内核 libxray.so 用 zopfli 极限重压缩（其余条目 deflate level9，
   STORED 条目保持原样），并按内容哈希缓存，同架构只压一次；
2. 剥离旧 v1 签名文件（随后用同一密钥重签，保持可覆盖安装）；
3. 手工按原顺序重写 zip（保留条目元数据），写完做 CRC 自检；
4. zipalign 对齐 → apksigner 重签名 → verify 校验 → 原地替换。

用法:
    python3 repack-apk.py <apk文件或目录>... [--skip-sign]

环境变量（重签名时需要，工作流已提供）:
    KS_FILE  密钥库路径   KS_PASS  密码   KS_ALIAS  别名
    ZIPALIGN / APKSIGNER  可选，工具路径覆盖
"""
import glob
import hashlib
import os
import shutil
import struct
import subprocess
import sys
import zipfile
import zlib

try:
    import zopfli.zopfli as _zopfli
except Exception:  # noqa: BLE001
    _zopfli = None

ZOPFLI_ITERS = 5
SIG_EXTS = ('.SF', '.RSA', '.DSA', '.EC')


def log(msg):
    print(msg, flush=True)


def is_v1_sig(name):
    """旧 v1 签名文件：META-INF/MANIFEST.MF 与 META-INF/*.SF|RSA|DSA|EC（仅顶层）。"""
    n = name.upper()
    if not n.startswith('META-INF/'):
        return False
    rest = n[len('META-INF/'):]
    if '/' in rest:
        return False
    return rest == 'MANIFEST.MF' or rest.endswith(SIG_EXTS)


def deflate_raw(data):
    c = zlib.compressobj(9, zlib.DEFLATED, -15, 9)
    return c.compress(data) + c.flush()


def zopfli_raw(data):
    """zopfli 输出为 zlib 容器（2 字节头 + deflate + 4 字节 adler32），截取裸流。"""
    if _zopfli is None:
        return None
    out = _zopfli.compress(data, numiterations=ZOPFLI_ITERS, verbose=0)
    if len(out) < 6 or (out[1] & 0x20):  # FDICT 不支持
        return None
    return out[2:-4]


def compress_entry(name, data, method, cache):
    if method == zipfile.ZIP_STORED:
        return data
    if method != zipfile.ZIP_DEFLATED:
        raise RuntimeError('不支持的压缩方式 %d: %s' % (method, name))
    if name.endswith('.so'):
        key = hashlib.sha256(data).digest()
        raw = cache.get(key)
        if raw is None:
            raw = zopfli_raw(data)
            src = 'zopfli' if raw is not None else 'deflate9(回退)'
            if raw is None:
                log('  ! zopfli 不可用，回退 level9: %s' % name)
            else:
                log('  zopfli i%d: %s (%.1f MB -> %.2f MB)'
                    % (ZOPFLI_ITERS, name, len(data) / 1e6, len(raw) / 1e6))
            raw = raw or deflate_raw(data)
            cache[key] = raw
        return raw
    return deflate_raw(data)


def verify_raw(raw, data):
    d = zlib.decompressobj(-15)
    if d.decompress(raw) + d.flush() != data:
        raise RuntimeError('压缩流自检失败')


def dos_datetime(date_time):
    y, m, d, h, mi, s = date_time
    return ((h << 11) | (mi << 5) | (s // 2),
            (((y - 1980) & 0x7f) << 9) | ((m & 0x0f) << 5) | (d & 0x1f))


def build_entry(info, data, raw):
    name_b = info.filename.encode('utf-8')
    flags = info.flag_bits & ~0x8 & ~0x1  # 去掉 data-descriptor 与加密位
    if info.filename.encode('utf-8') != info.filename.encode('ascii', 'ignore'):
        flags |= 0x800  # UTF-8 名称
    dtime, ddate = dos_datetime(info.date_time)
    return {
        'name_b': name_b,
        'flags': flags,
        'method': info.compress_type,
        'dtime': dtime,
        'ddate': ddate,
        'crc': zlib.crc32(data) & 0xffffffff,
        'csize': len(raw),
        'usize': len(data),
        'extra': info.extra or b'',
        'comment': info.comment or b'',
        'create_system': info.create_system,
        'create_version': info.create_version,
        'extract_version': info.extract_version,
        'internal_attr': info.internal_attr,
        'external_attr': info.external_attr,
        'raw': raw,
    }


def write_zip(out_path, entries):
    with open(out_path, 'wb') as fo:
        central = []
        for e in entries:
            off = fo.tell()
            fo.write(struct.pack(
                '<IHHHHHIIIHH',
                0x04034b50, 20, e['flags'], e['method'],
                e['dtime'], e['ddate'],
                e['crc'], e['csize'], e['usize'],
                len(e['name_b']), len(e['extra'])))
            fo.write(e['name_b'])
            fo.write(e['extra'])
            fo.write(e['raw'])
            central.append((e, off))
        cd_off = fo.tell()
        for e, off in central:
            fo.write(struct.pack(
                '<IHHHHHHIIIHHHHHII',
                0x02014b50,
                (e['create_system'] << 8) | e['create_version'],
                e['extract_version'],
                e['flags'], e['method'],
                e['dtime'], e['ddate'],
                e['crc'], e['csize'], e['usize'],
                len(e['name_b']), len(e['extra']), len(e['comment']),
                0, e['internal_attr'], e['external_attr'], off))
            fo.write(e['name_b'])
            fo.write(e['extra'])
            fo.write(e['comment'])
        cd_size = fo.tell() - cd_off
        fo.write(struct.pack(
            '<IHHHHIIH', 0x06054b50, 0, 0, len(central), len(central),
            cd_size, cd_off, 0))


def find_tool(name):
    env = os.environ.get(name.upper())
    if env and os.path.isfile(env):
        return env
    p = shutil.which(name)
    if p:
        return p
    roots = [os.environ.get('ANDROID_SDK_ROOT'), os.environ.get('ANDROID_HOME'),
             os.path.expanduser('~/android-sdk')]
    sm = shutil.which('sdkmanager')
    if sm:
        # sdkmanager 位于 <SDK>/cmdline-tools/<ver>/bin
        roots.append(os.path.dirname(os.path.dirname(os.path.dirname(sm))))
    for root in roots:
        if not root:
            continue
        hits = sorted(glob.glob(os.path.join(root, 'build-tools', '*', name)))
        if hits:
            return hits[-1]
    raise RuntimeError('找不到 %s（工作流应先安装 build-tools）' % name)


def run(cmd):
    log('  $ ' + ' '.join(cmd))
    subprocess.run(cmd, check=True)


def repack(apk, skip_sign, cache):
    before = os.path.getsize(apk)
    tmp = apk + '.repack'
    with zipfile.ZipFile(apk) as zin:
        infos = [i for i in zin.infolist() if not is_v1_sig(i.filename)]
        entries = []
        for info in infos:
            data = zin.read(info.filename)  # 读取时已校验 CRC
            raw = compress_entry(info.filename, data, info.compress_type, cache)
            if info.compress_type == zipfile.ZIP_DEFLATED:
                verify_raw(raw, data)
            entries.append(build_entry(info, data, raw))
    write_zip(tmp, entries)
    with zipfile.ZipFile(tmp) as z:
        bad = z.testzip()
        if bad:
            raise RuntimeError('CRC 校验失败: %s' % bad)
        if len(z.infolist()) != len(entries):
            raise RuntimeError('条目数不一致')
    if skip_sign:
        os.replace(tmp, apk)
        return before, os.path.getsize(apk)

    ks = os.environ.get('KS_FILE', os.path.expanduser('~/ks/release.jks'))
    ks_pass = os.environ['KS_PASS']
    ks_alias = os.environ.get('KS_ALIAS', 'lt')
    aligned, signed = apk + '.align', apk + '.signed'
    try:
        run([find_tool('zipalign'), '-f', '-p', '4', tmp, aligned])
        run([find_tool('apksigner'), 'sign',
             '--ks', ks, '--ks-pass', 'env:KS_PASS',
             '--key-pass', 'env:KS_PASS', '--ks-key-alias', ks_alias,
             '--out', signed, aligned])
        run([find_tool('apksigner'), 'verify', '--verbose', signed])
        os.replace(signed, apk)
    finally:
        for f in (tmp, aligned, signed):
            if os.path.exists(f):
                os.remove(f)
    return before, os.path.getsize(apk)


def collect(paths):
    apks = []
    for p in paths:
        if os.path.isdir(p):
            for root, _, files in os.walk(p):
                apks += [os.path.join(root, f) for f in files
                         if f.endswith('-release.apk')]
        elif p.endswith('.apk'):
            apks.append(p)
        else:
            raise RuntimeError('不是 apk: %s' % p)
    if not apks:
        raise RuntimeError('未找到 *-release.apk')
    return sorted(set(apks))


def main(argv):
    skip_sign = '--skip-sign' in argv
    args = [a for a in argv if a != '--skip-sign']
    if not args:
        log(__doc__)
        return 2
    if _zopfli is None:
        log('! 未安装 zopfli，将仅用 deflate level9（收益很小）')
    cache = {}
    total_before = total_after = 0
    for apk in collect(args):
        log('==> %s' % apk)
        b, a = repack(apk, skip_sign, cache)
        total_before += b
        total_after += a
        log('  %.2f MB -> %.2f MB (省 %.2f MB, %.1f%%)'
            % (b / 1e6, a / 1e6, (b - a) / 1e6, 100.0 * (b - a) / b))
    log('合计: %.2f MB -> %.2f MB (省 %.2f MB, %.1f%%)'
        % (total_before / 1e6, total_after / 1e6,
           (total_before - total_after) / 1e6,
           100.0 * (total_before - total_after) / total_before))
    return 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
