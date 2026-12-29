#!/usr/bin/env python3
"""
DNS log: shows which sites the TV contacts and can block unwanted ones.
Works with any TV, not only Android.

Usage:
  1. Run on a computer in the same network:  python3 tools/dns-watch.py
     (allow incoming connections if the firewall asks; port 53 may need sudo on Linux)
  2. On the TV: Settings → Network → your network → manual IP settings →
     enter this computer's address in the DNS field (the script prints it at startup).
  3. Use the TV and watch which hostnames it looks up.
     Ctrl+C stops and writes a summary to reports/dns-*.txt

Blocking:  python3 tools/dns-watch.py --block tools/blocklist.txt

What the script cannot see: apps that connect to hard-coded IP addresses
without DNS lookups. So an empty log does not mean there is no tracking.
While the script is stopped but its address is set on the TV, the TV has no internet;
after checking, switch the TV back to automatic network settings.
"""

import argparse
import collections
import concurrent.futures
import datetime
import os
import socket
import struct
import sys
import threading

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPORTS = os.path.join(ROOT, "reports")
TYPES = {1: "A", 2: "NS", 5: "CNAME", 12: "PTR", 15: "MX", 16: "TXT", 28: "AAAA", 33: "SRV",
         64: "SVCB", 65: "HTTPS"}


def my_ip():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("192.0.2.1", 9))  # no packets are sent, the OS just picks the local address
        return s.getsockname()[0]
    except OSError:
        return "unknown; check System Settings → Network"
    finally:
        s.close()


def parse_question(data):
    """Extracts the hostname and record type from a query."""
    if len(data) < 17:
        raise ValueError("packet too short")
    i, labels = 12, []
    while True:
        n = data[i]
        if n == 0:
            i += 1
            break
        if n & 0xC0:
            raise ValueError("compressed name in question")
        labels.append(data[i + 1:i + 1 + n].decode("ascii", "replace"))
        i += 1 + n
    qtype = struct.unpack("!H", data[i:i + 2])[0]
    return ".".join(labels).lower(), qtype, i + 4


def refuse(data, qend):
    """An NXDOMAIN reply to a blocked query."""
    return data[:2] + b"\x81\x83" + b"\x00\x01\x00\x00\x00\x00\x00\x00" + data[12:qend]


def load_blocklist(path):
    if not path:
        return set()
    with open(path, encoding="utf-8") as f:
        rows = [l.split("#")[0].strip().lower().strip(".") for l in f]
    return {r for r in rows if r}


def is_blocked(name, blocklist):
    parts = name.split(".")
    return any(".".join(parts[i:]) in blocklist for i in range(len(parts)))


def main():
    ap = argparse.ArgumentParser(description="Log of the TV's DNS queries")
    ap.add_argument("--block", help="file with hostnames to block")
    ap.add_argument("--only", help="show only queries from this address (the TV's address)")
    ap.add_argument("--upstream", default="1.1.1.1", help="real upstream DNS server (default 1.1.1.1)")
    ap.add_argument("--port", type=int, default=53)
    ap.add_argument("--all", action="store_true", help="print every query, not only new hostnames")
    args = ap.parse_args()

    blocklist = load_blocklist(args.block)
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        sock.bind(("0.0.0.0", args.port))
    except PermissionError:
        sys.exit("The OS refused port %d. Run: sudo python3 tools/dns-watch.py" % args.port)
    except OSError as e:
        sys.exit("Port %d is busy (%s). Stop the other DNS server on this computer (on macOS, Internet Sharing)." % (args.port, e))

    os.makedirs(REPORTS, exist_ok=True)
    stamp = datetime.datetime.now().strftime("%Y-%m-%d_%H%M")
    log_path = os.path.join(REPORTS, "dns-%s.log" % stamp)
    log = open(log_path, "a", encoding="utf-8")
    counts = collections.defaultdict(collections.Counter)  # client → hostname → count
    blocked_seen = collections.Counter()
    lock = threading.Lock()

    print("This computer's address: %s  ← enter it in the TV's DNS field" % my_ip())
    if blocklist:
        print("Blocking hostnames from the list: %d" % len(blocklist))
    print("Waiting for queries… (Ctrl+C to stop and show the summary)\n")

    def handle(data, addr):
        try:
            name, qtype, qend = parse_question(data)
        except (ValueError, IndexError, struct.error):
            return
        client = addr[0]
        block = is_blocked(name, blocklist)
        now = datetime.datetime.now().strftime("%H:%M:%S")
        with lock:
            first = name not in counts[client]
            counts[client][name] += 1
            if block:
                blocked_seen[name] += 1
            log.write("%s %s %s %s%s\n" % (now, client, TYPES.get(qtype, qtype), name,
                                           " BLOCKED" if block else ""))
            log.flush()
            if (first or args.all) and (not args.only or args.only == client):
                print("%s  %-15s  %s%s" % (now, client, name, "   ← blocked" if block else ""))
        if block:
            sock.sendto(refuse(data, qend), addr)
            return
        up = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        up.settimeout(4)
        try:
            up.sendto(data, (args.upstream, 53))
            answer, _ = up.recvfrom(4096)
            sock.sendto(answer, addr)
        except OSError:
            pass  # the TV will retry the query itself
        finally:
            up.close()

    pool = concurrent.futures.ThreadPoolExecutor(max_workers=32)
    try:
        while True:
            data, addr = sock.recvfrom(4096)
            pool.submit(handle, data, addr)
    except KeyboardInterrupt:
        pass
    finally:
        pool.shutdown(wait=False)
        log.close()

    summary_path = os.path.join(REPORTS, "dns-%s.txt" % stamp)
    lines = []
    for client in sorted(counts):
        total = sum(counts[client].values())
        lines.append("Device %s: %d queries, %d distinct hostnames" % (client, total, len(counts[client])))
        for name, n in counts[client].most_common():
            lines.append("  %5d  %s%s" % (n, name, "   (blocked)" if name in blocked_seen else ""))
        lines.append("")
    if not lines:
        lines.append("No queries. Check that the TV's DNS field contains this computer's address.")
    with open(summary_path, "w", encoding="utf-8") as f:
        f.write("\n".join(lines) + "\n")

    print("\n\n" + "\n".join(lines[:60]))
    if len(lines) > 60:
        print("… full list in the file")
    print("Summary: %s" % os.path.relpath(summary_path, ROOT))
    print("All queries by time: %s" % os.path.relpath(log_path, ROOT))


if __name__ == "__main__":
    main()
