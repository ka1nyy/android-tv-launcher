"""tv.py play: sends a song to the TV over AirPlay the way an iPhone does, to test sound without one.

It speaks AirPlay 1 (RAOP): RTSP for control, RTP over UDP for the samples. The samples go
uncompressed and unencrypted, which the launcher's receiver accepts.
"""

import array
import collections
import contextlib
import os
import re
import socket
import struct
import sys
import threading
import time
import wave

from .device import adb, connect

RATE = 44100
FRAMES = 352          # samples per packet, as the iPhone sends them
BYTES = FRAMES * 4
LEAD = 0.5            # seconds sent ahead of time, so that a Wi-Fi hiccup is not heard
KEPT = 1024           # packets kept in case the TV asks for them again


def read_wav(path):
    """The samples of a CD-quality WAV file in network byte order."""
    try:
        with wave.open(path, "rb") as song:
            if (song.getframerate(), song.getnchannels(), song.getsampwidth()) == (RATE, 2, 2):
                samples = array.array("h", song.readframes(song.getnframes()))
                if sys.byteorder == "little":
                    samples.byteswap()
                return samples.tobytes()
    except (wave.Error, EOFError):
        pass
    sys.exit("The song must be a 16-bit stereo WAV at 44.1 kHz. ffmpeg makes one from any file:\n"
             '  ffmpeg -i "%s" -ar 44100 -ac 2 -c:a pcm_s16le song.wav' % path)


def dmap(tag, value):
    return tag + struct.pack(">I", len(value)) + value


def song_tags(title, artist, album):
    """Title, artist and album in the format iTunes uses."""
    return dmap(b"mlit", dmap(b"minm", title.encode()) + dmap(b"asar", artist.encode())
                + dmap(b"asal", album.encode()))


class Rtsp:
    """The control connection."""

    def __init__(self, host, port):
        self.socket = socket.create_connection((host, port), timeout=10)
        self.answers = self.socket.makefile("rb")
        self.url = "rtsp://%s/1" % self.socket.getsockname()[0]
        self.number = 0

    def close(self):
        self.answers.close()
        self.socket.close()

    def ask(self, method, body=b"", **headers):
        self.number += 1
        lines = ["%s %s RTSP/1.0" % (method, self.url), "CSeq: %d" % self.number,
                 "User-Agent: tv.py", "Content-Length: %d" % len(body)]
        lines += ["%s: %s" % (name.replace("_", "-"), value) for name, value in headers.items()]
        self.socket.sendall("\r\n".join(lines).encode() + b"\r\n\r\n" + body)
        status = self.answers.readline().decode().split(" ", 2)
        if status == [""]:
            raise ConnectionError("it closed the connection")
        answer = {}
        for line in iter(self.answers.readline, b"\r\n"):
            if not line:
                break
            name, _, value = line.decode().partition(":")
            answer[name.strip().lower()] = value.strip()
        self.answers.read(int(answer.get("content-length", 0)))
        if status[1:2] != ["200"]:
            sys.exit("The TV refused %s: %s" % (method, " ".join(status).strip()))
        return answer

    def set(self, kind, body):
        self.ask("SET_PARAMETER", body, Content_Type=kind)


def resend_on_request(control, sent):
    """Give the TV the packets it lost. sent maps sequence numbers to packets."""
    while True:
        try:
            message, address = control.recvfrom(64)
        except OSError:
            return
        if len(message) < 8 or message[1] & 0x7F != 0x55:
            continue
        first, count = struct.unpack(">HH", message[4:8])
        for number in range(first, first + count):
            packet = sent.get(number & 0xFFFF)
            if packet:
                control.sendto(b"\x80\xd6\x00\x01" + packet, address)


def stream(samples, audio, address, sent):
    """Send the song in real time."""
    start = time.monotonic() - LEAD
    for number, offset in enumerate(range(0, len(samples), BYTES)):
        sequence = number & 0xFFFF
        packet = struct.pack(">BBHII", 0x80, 0x60 if number else 0xE0, sequence, number * FRAMES, 1)
        packet += samples[offset:offset + BYTES]
        sent[sequence] = packet
        if len(sent) > KEPT:
            sent.popitem(last=False)
        audio.sendto(packet, address)
        time.sleep(max(0, start + number * FRAMES / RATE - time.monotonic()))
    time.sleep(LEAD)


@contextlib.contextmanager
def route(target, port):
    """Address of the receiver and a function that opens a UDP port on it."""
    if not target.startswith("emulator-"):
        yield target.split(":")[0], port, lambda udp: None
        return
    # The emulator is behind its own router, so its ports have to be brought out to this computer.
    serial, opened = connect(target), []

    def open_udp(udp):
        opened.append(udp)
        adb(serial, "emu", "redir", "add", "udp:%d:%d" % (udp, udp))

    local = int(adb(serial, "forward", "tcp:0", "tcp:%d" % port))
    try:
        yield "127.0.0.1", local, open_udp
    finally:
        adb(serial, "forward", "--remove", "tcp:%d" % local)
        for udp in opened:
            adb(serial, "emu", "redir", "del", "udp:%d" % udp)


def cmd_play(args):
    samples = read_wav(args.song)
    control = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    control.bind(("", 0))
    audio = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        with control, audio, route(args.target, args.port) as (host, port, open_udp), \
                contextlib.closing(Rtsp(host, port)) as tv:
            perform(tv, control, audio, host, open_udp, samples, args)
    except OSError as error:
        sys.exit("%s is not playing (%s). Is the speaker on? Settings → AirPlay speaker." % (args.target, error))


def perform(tv, control, audio, host, open_udp, samples, args):
    tv.ask("ANNOUNCE", b"v=0\r\nm=audio 0 RTP/AVP 96\r\na=rtpmap:96 L16/44100/2\r\n", Content_Type="application/sdp")
    ports = tv.ask("SETUP", Transport="RTP/AVP/UDP;unicast;mode=record;control_port=%d" % control.getsockname()[1])
    audio_port = int(re.search(r"server_port=(\d+)", ports["transport"]).group(1))
    open_udp(audio_port)
    tv.ask("RECORD")
    tv.set("text/parameters", b"volume: %.1f\r\n" % args.volume)
    title = args.title or os.path.splitext(os.path.basename(args.song))[0]
    tv.set("application/x-dmap-tagged", song_tags(title, args.artist, args.album))
    tv.set("text/parameters", b"progress: 0/0/%d\r\n" % (len(samples) // 4))
    if args.cover:
        with open(args.cover, "rb") as f:
            tv.set("image/png" if args.cover.endswith(".png") else "image/jpeg", f.read())

    sent = collections.OrderedDict()
    threading.Thread(target=resend_on_request, args=(control, sent), daemon=True).start()
    print("Playing %s. Ctrl+C stops it." % title)
    try:
        stream(samples, audio, (host, audio_port), sent)
    except KeyboardInterrupt:
        print()
    tv.ask("TEARDOWN")
