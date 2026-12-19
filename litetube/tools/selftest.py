#!/usr/bin/env python3
"""纯 Java VLESS 内核的本地端到端自测。

流程：
  1. 起一个 echo 服务（目标站点替身）；
  2. 起 mock VLESS 服务器（TLS+TCP / TLS+WebSocket / 明文 TCP），解析 VLESS 头并转发；
  3. 编译 tools/SelfTest.java（连同 app 里的三个内核类），让它通过纯 Java 内核（JavaEngine）走 CONNECT 回显；
  4. 全部通过返回 0。

用法：
  python3 tools/selftest.py            # 需要 javac / java / openssl 在 PATH 中
"""
import base64
import hashlib
import os
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time

UUID_STR = "b831381d-6324-4d53-ad4f-8cf9d8b1e2b3"
UUID_BIN = bytes.fromhex(UUID_STR.replace("-", ""))

ECHO_PORT = 18081
HTTP_PORT = 18082
HTTPS_PORT = 18083
TLS_PORT = 18443
WS_PORT = 18444
PLAIN_PORT = 18445
PLAIN_WS_PORT = 18446

HERE = os.path.dirname(os.path.abspath(__file__))
APP = os.path.join(os.path.dirname(HERE), "app", "src", "main", "java")


# ----------------------------------------------------------------- 传输抽象
class RawStream:
    def __init__(self, sock):
        self.sock = sock

    def read_exact(self, n):
        buf = b""
        while len(buf) < n:
            d = self.sock.recv(n - len(buf))
            if not d:
                raise EOFError("closed")
            buf += d
        return buf

    def read_some(self, n):
        return self.sock.recv(n)

    def write(self, data):
        self.sock.sendall(data)


class WsStream:
    """服务端视角的 WebSocket：收掩码帧，发非掩码帧。"""

    def __init__(self, sock, pending=b""):
        self.sock = sock
        self.buf = pending

    def _recv(self, n):
        while len(self.buf) < n:
            d = self.sock.recv(65536)
            if not d:
                raise EOFError("closed")
            self.buf += d
        out, self.buf = self.buf[:n], self.buf[n:]
        return out

    def _frame(self):
        b0, b1 = self._recv(2)
        op = b0 & 0x0F
        masked = b1 & 0x80
        ln = b1 & 0x7F
        if ln == 126:
            ln = int.from_bytes(self._recv(2), "big")
        elif ln == 127:
            ln = int.from_bytes(self._recv(8), "big")
        mask = self._recv(4) if masked else None
        data = self._recv(ln) if ln else b""
        if mask:
            data = bytes(c ^ mask[i % 4] for i, c in enumerate(data))
        if op == 0x8:
            raise EOFError("ws close")
        if op == 0x9:
            self.send_frame(0xA, data)
            return b""
        if op == 0xA:
            return b""
        return data

    def read_exact(self, n):
        while len(self.buf) < n:
            self.buf += self._frame()
        out, self.buf = self.buf[:n], self.buf[n:]
        return out

    def read_some(self, n):
        while True:
            if self.buf:
                out, self.buf = self.buf[:n], self.buf[n:]
                return out
            data = self._frame()
            if data:
                return data

    def send_frame(self, op, data):
        hdr = bytes([0x80 | op])
        n = len(data)
        if n < 126:
            hdr += bytes([n])
        elif n < 65536:
            hdr += bytes([126]) + n.to_bytes(2, "big")
        else:
            hdr += bytes([127]) + n.to_bytes(8, "big")
        self.sock.sendall(hdr + data)

    def write(self, data):
        self.send_frame(0x2, data)


# ------------------------------------------------------------------ VLESS 服务
def read_request(stream):
    ver = stream.read_exact(1)[0]
    uid = stream.read_exact(16)
    addon = stream.read_exact(1)[0]
    if addon:
        stream.read_exact(addon)
    cmd = stream.read_exact(1)[0]
    port = int.from_bytes(stream.read_exact(2), "big")
    atyp = stream.read_exact(1)[0]
    if atyp == 1:
        host = socket.inet_ntoa(stream.read_exact(4))
    elif atyp == 2:
        host = stream.read_exact(stream.read_exact(1)[0]).decode()
    elif atyp == 3:
        host = socket.inet_ntop(socket.AF_INET6, stream.read_exact(16))
    else:
        raise ValueError("bad atyp %d" % atyp)
    if ver != 0:
        raise ValueError("bad version %d" % ver)
    if cmd != 1:
        raise ValueError("bad command %d" % cmd)
    if uid != UUID_BIN:
        raise ValueError("uuid mismatch: %s" % uid.hex())
    return host, port


def relay(src, dst):
    try:
        while True:
            data = src.read_some(16384)
            if not data:
                break
            dst.write(data)
    except Exception:
        pass
    finally:
        for s in (src, dst):
            try:
                s.sock.close()
            except Exception:
                pass


def ws_upgrade(conn):
    buf = b""
    while b"\r\n\r\n" not in buf:
        d = conn.recv(4096)
        if not d:
            raise EOFError("closed")
        buf += d
    head, rest = buf.split(b"\r\n\r\n", 1)
    lines = head.split(b"\r\n")
    if not lines[0].startswith(b"GET "):
        raise ValueError("ws: not a GET")
    key = None
    for line in lines[1:]:
        k, _, v = line.partition(b":")
        if k.strip().lower() == b"sec-websocket-key":
            key = v.strip()
    if key is None:
        raise ValueError("ws: no key")
    accept = base64.b64encode(hashlib.sha1(
        key + b"258EAFA5-E914-47DA-95CA-C5AB0DC85B11").digest())
    conn.sendall(b"HTTP/1.1 101 Switching Protocols\r\n"
                 b"Upgrade: websocket\r\n"
                 b"Connection: Upgrade\r\n"
                 b"Sec-WebSocket-Accept: " + accept + b"\r\n\r\n")
    return rest


def worker(conn, mode, ctx, port=0):
    try:
        if mode in ("tls", "wstls"):
            conn = ctx.wrap_socket(conn, server_side=True)
        if mode in ("ws", "wstls"):
            pending = ws_upgrade(conn)
            stream = WsStream(conn, pending)
        else:
            stream = RawStream(conn)
        host, tport = read_request(stream)
        print("  [mock:%s:%d] → %s:%d" % (mode, port, host, tport), file=sys.stderr)
        target = socket.create_connection((host, tport), timeout=5)
        target.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        stream.write(b"\x00\x00")  # VLESS 响应头：版本 + 附加长度
        up = RawStream(target)
        threading.Thread(target=relay, args=(up, stream), daemon=True).start()
        relay(stream, up)
    except Exception as e:  # noqa: BLE001
        print("  [mock:%s] %s" % (mode, e), file=sys.stderr)
        try:
            conn.close()
        except Exception:
            pass


def serve(port, mode, ctx=None):
    ls = socket.socket()
    ls.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    ls.bind(("127.0.0.1", port))
    ls.listen(32)

    def loop():
        while True:
            try:
                c, _ = ls.accept()
            except OSError:
                return
            print("  [mock:%s:%d] conn" % (mode, port), file=sys.stderr)
            threading.Thread(target=worker, args=(c, mode, ctx, port), daemon=True).start()

    t = threading.Thread(target=loop, daemon=True)
    t.start()
    return ls


def echo_worker(conn):
    try:
        while True:
            d = conn.recv(16384)
            if not d:
                break
            conn.sendall(d)
    except Exception:
        pass
    finally:
        conn.close()


def echo_server(port):
    ls = socket.socket()
    ls.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    ls.bind(("127.0.0.1", port))
    ls.listen(32)

    def loop():
        while True:
            try:
                c, _ = ls.accept()
            except OSError:
                return
            threading.Thread(target=echo_worker, args=(c,), daemon=True).start()

    threading.Thread(target=loop, daemon=True).start()
    return ls


def http_worker(conn):
    try:
        buf = b""
        while b"\r\n\r\n" not in buf:
            d = conn.recv(4096)
            if not d:
                return
            buf += d
        head = buf.split(b"\r\n", 1)[0]
        path = head.split(b" ")[1] if b" " in head else b"/"
        body = b"hello-vless"
        if path.startswith(b"/chunked"):
            conn.sendall(b"HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n"
                         b"Transfer-Encoding: chunked\r\nConnection: close\r\n\r\n")
            conn.sendall(b"6\r\nhello-\r\n")
            conn.sendall(b"5\r\nvless\r\n")
            conn.sendall(b"0\r\n\r\n")
        else:
            conn.sendall(b"HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n"
                         b"Content-Length: " + str(len(body)).encode() + b"\r\n"
                         b"Connection: close\r\n\r\n" + body)
    except Exception:
        pass
    finally:
        conn.close()


def http_server(port):
    ls = socket.socket()
    ls.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    ls.bind(("127.0.0.1", port))
    ls.listen(32)

    def loop():
        while True:
            try:
                c, _ = ls.accept()
            except OSError:
                return
            threading.Thread(target=http_worker, args=(c,), daemon=True).start()

    threading.Thread(target=loop, daemon=True).start()
    return ls


def https_worker(conn, ctx):
    try:
        conn = ctx.wrap_socket(conn, server_side=True)
    except Exception:
        try:
            conn.close()
        except Exception:
            pass
        return
    http_worker(conn)


def https_server(port, ctx):
    ls = socket.socket()
    ls.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    ls.bind(("127.0.0.1", port))
    ls.listen(32)

    def loop():
        while True:
            try:
                c, _ = ls.accept()
            except OSError:
                return
            threading.Thread(target=https_worker, args=(c, ctx), daemon=True).start()

    threading.Thread(target=loop, daemon=True).start()
    return ls


def make_cert(tmp):
    cert, key = os.path.join(tmp, "c.pem"), os.path.join(tmp, "k.pem")
    subprocess.run(
        ["openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes",
         "-keyout", key, "-out", cert, "-days", "3650",
         "-subj", "/CN=localhost",
         "-addext", "subjectAltName=DNS:localhost,IP:127.0.0.1"],
        check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    return cert, key


def main():
    for tool in ("javac", "java", "openssl"):
        if not shutil.which(tool):
            print("缺少 %s，跳过自测（CI 上会有）" % tool)
            return 0

    tmp = tempfile.mkdtemp(prefix="lt-selftest-")
    cert, key = make_cert(tmp)

    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(cert, key)

    servers = [echo_server(ECHO_PORT),
               http_server(HTTP_PORT),
               https_server(HTTPS_PORT, ctx),
               serve(TLS_PORT, "tls", ctx),
               serve(WS_PORT, "wstls", ctx),
               serve(PLAIN_PORT, "plain")]

    out = os.path.join(tmp, "classes")
    os.makedirs(out)
    print("编译内核 + 自测用例 …")
    subprocess.run(["javac", "-nowarn", "-source", "8", "-target", "8",
                    "-d", out, "-sourcepath", APP,
                    os.path.join(HERE, "SelfTest.java")],
                   check=True)

    links = [
        "vless://%s@127.0.0.1:%d?security=tls&sni=localhost&allowInsecure=1&type=tcp#tls-tcp"
        % (UUID_STR, TLS_PORT),
        "vless://%s@127.0.0.1:%d?security=tls&sni=localhost&allowInsecure=1&type=ws&path=%%2Fws#tls-ws"
        % (UUID_STR, WS_PORT),
        "vless://%s@127.0.0.1:%d?security=none&type=tcp#plain-tcp" % (UUID_STR, PLAIN_PORT),
        "vless://%s@127.0.0.1:%d?security=none&type=ws&path=%%2Fws#plain-ws" % (UUID_STR, PLAIN_WS_PORT),
    ]
    # 明文 WS 额外起一个服务
    servers.append(serve(PLAIN_WS_PORT, "ws"))

    time.sleep(0.3)
    print("运行端到端用例 …")
    rc = subprocess.run(["java", "-cp", out, "com.lite.tube.SelfTest",
                         str(ECHO_PORT), str(HTTP_PORT), str(HTTPS_PORT)] + links).returncode
    for s in servers:
        try:
            s.close()
        except Exception:
            pass
    shutil.rmtree(tmp, ignore_errors=True)
    return rc


if __name__ == "__main__":
    sys.exit(main())
