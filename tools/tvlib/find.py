"""`tv.py find`: look for TVs on the network over SSDP and mDNS."""

import re
import socket
import struct
import time
import urllib.request


def ssdp(target=None, wait=3.0):
    """Discover devices on the network (the same way phones find TVs)."""
    msg = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\n"
           "MX: 2\r\nST: ssdp:all\r\n\r\n").encode()
    found = {}
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.settimeout(0.5)
        s.sendto(msg, (target or "239.255.255.250", 1900))
        end = time.time() + wait
        while time.time() < end:
            try:
                data, addr = s.recvfrom(4096)
            except socket.timeout:
                continue
            m = re.search(rb"(?im)^location:\s*(\S+)", data)
            if m:
                found.setdefault(addr[0], set()).add(m.group(1).decode("ascii", "replace"))
        s.close()
    except OSError as e:
        print("Network discovery failed: %s" % e)
    return found


def mdns_who(service, wait=2.5):
    """Addresses of devices announcing a service on the network, e.g. _airplay._tcp."""
    name = service + ".local"
    query = struct.pack("!HHHHHH", 0, 0, 1, 0, 0, 0)
    query += b"".join(bytes([len(part)]) + part.encode() for part in name.split(".")) + b"\0"
    query += struct.pack("!HH", 12, 0x8001)  # PTR type; ask for a unicast reply
    found = set()
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.settimeout(0.5)
        s.sendto(query, ("224.0.0.251", 5353))
        end = time.time() + wait
        while time.time() < end:
            try:
                _, addr = s.recvfrom(9000)
                found.add(addr[0])
            except socket.timeout:
                continue
        s.close()
    except OSError:
        pass
    return found


def airplay_devices():
    return mdns_who("_airplay._tcp") | mdns_who("_raop._tcp")


def describe(url):
    """Name, manufacturer and model from the device description."""
    try:
        with urllib.request.urlopen(url, timeout=3) as r:
            xml = r.read(200000).decode("utf-8", "replace")
    except (OSError, ValueError):  # unreachable device or malformed URL in its SSDP reply
        return {}
    out = {}
    for tag in ("friendlyName", "manufacturer", "modelName", "modelNumber"):
        m = re.search(r"<%s>([^<]*)</%s>" % (tag, tag), xml)
        if m and m.group(1).strip():
            out[tag] = m.group(1).strip()
    return out


def cmd_find(args):
    print("Looking for devices on the network (3 seconds)…")
    found = ssdp()
    if not found:
        print("Nobody answered. Find the address on the TV: Settings → Network → IP address.")
    for ip in sorted(found, key=lambda x: [int(p) for p in x.split(".")]):
        info = {}
        for url in sorted(found[ip]):
            info = describe(url)
            if info:
                break
        name = " / ".join(info.get(k, "") for k in ("friendlyName", "manufacturer", "modelName")
                          if info.get(k))
        print("  %-16s %s" % (ip, name or "(no description)"))
    air = airplay_devices()
    if air:
        print("\nAccept screen mirroring from iPhone and Mac (AirPlay): " + ", ".join(sorted(air)))
    print("\nNext: python3 tools/tv.py probe <TV address>")
