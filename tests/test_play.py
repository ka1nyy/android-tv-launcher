"""tv.py play against a pretend TV: the same requests and packets the launcher expects."""

import os
import socket
import struct
import sys
import tempfile
import threading
import types
import unittest
import wave

sys.path.insert(0, os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "tools"))
from tvlib import play  # noqa: E402


class PretendTv(threading.Thread):
    def __init__(self):
        super().__init__(daemon=True)
        self.server = socket.create_server(("127.0.0.1", 0))
        self.port = self.server.getsockname()[1]
        self.audio = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.audio.bind(("127.0.0.1", 0))
        self.audio.settimeout(5)
        self.requests = []

    def run(self):
        connection, _ = self.server.accept()
        self.server.close()
        with connection, connection.makefile("rb") as lines:
            for line in lines:
                method = line.decode().split()[0]
                headers = {}
                for header in iter(lines.readline, b"\r\n"):
                    name, _, value = header.decode().partition(":")
                    headers[name.lower()] = value.strip()
                self.requests.append((method, headers, lines.read(int(headers["content-length"]))))
                connection.sendall(("RTSP/1.0 200 OK\r\nTransport: RTP/AVP/UDP;server_port=%d\r\n\r\n"
                                    % self.audio.getsockname()[1]).encode())


class PlayTests(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.song = os.path.join(folder.name, "tone.wav")

    def write(self, rate):
        with wave.open(self.song, "wb") as f:
            f.setnchannels(2)
            f.setsampwidth(2)
            f.setframerate(rate)
            f.writeframes(struct.pack("<hh", 1, -2) * play.FRAMES * 3)

    def test_song_reaches_the_tv(self):
        self.write(play.RATE)
        tv = PretendTv()
        tv.start()
        play.cmd_play(types.SimpleNamespace(target="127.0.0.1", port=tv.port, song=self.song, title="Дом",
                                            artist="Кто-то", album="", cover=None, volume=-10))
        methods = [method for method, _, _ in tv.requests]
        self.assertEqual(methods[:3], ["ANNOUNCE", "SETUP", "RECORD"])
        self.assertEqual(methods[-1], "TEARDOWN")
        bodies = [body for _, _, body in tv.requests]
        self.assertTrue(any("Дом".encode() in body for body in bodies))
        self.assertIn(b"progress: 0/0/%d\r\n" % (play.FRAMES * 3), bodies)

        packets = [tv.audio.recv(2048) for _ in range(3)]
        tv.audio.close()
        self.assertEqual([struct.unpack(">H", p[2:4])[0] for p in packets], [0, 1, 2])
        self.assertEqual(packets[0][12:16], struct.pack(">hh", 1, -2))

    def test_speaker_is_off(self):
        self.write(play.RATE)
        with socket.create_server(("127.0.0.1", 0)) as closed:
            port = closed.getsockname()[1]
        with self.assertRaises(SystemExit) as stop:
            play.cmd_play(types.SimpleNamespace(target="127.0.0.1", port=port, song=self.song))
        self.assertIn("AirPlay speaker", str(stop.exception))

    def test_lost_packets_are_sent_again(self):
        control = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        control.bind(("127.0.0.1", 0))
        self.addCleanup(control.close)
        threading.Thread(target=play.resend_on_request, args=(control, {65535: b"last", 0: b"first"}), daemon=True).start()
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as tv:
            tv.settimeout(5)
            tv.sendto(struct.pack(">BBHHH", 0x80, 0xD5, 1, 65535, 2), control.getsockname())
            self.assertEqual([tv.recv(64)[4:] for _ in range(2)], [b"last", b"first"])

    def test_other_formats_are_explained(self):
        self.write(48000)
        with self.assertRaises(SystemExit) as stop:
            play.read_wav(self.song)
        self.assertIn("ffmpeg", str(stop.exception))


if __name__ == "__main__":
    unittest.main()
