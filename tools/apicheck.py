"""
Finds calls in the built launcher to Android APIs that do not exist on Android 5.0 (API 21).
Run after python3 build.py:   python3 tools/apicheck.py
Every reported line must be guarded in code by a Build.VERSION.SDK_INT check,
otherwise the launcher crashes on an old TV. The script does not verify that, it only lists the places.
"""
import glob
import os
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, ROOT)
from build import find_java, find_sdk, newest  # noqa: E402

SDK = find_sdk()
JAVAP = os.path.join(find_java(), "bin", "javap")
classes_dir = os.path.join(ROOT, "build", "shell", "classes")
api_xml, MIN = os.path.join(newest(SDK, "platforms"), "data", "api-versions.xml"), 21
if not os.path.isfile(api_xml) or not os.path.isdir(classes_dir):
    sys.exit("Needs a built launcher (python3 build.py) and an Android SDK platform with api-versions.xml.")

def ver(s):
    return float(s) if s else 1.0

api = {}
for c in ET.parse(api_xml).getroot().iter("class"):
    members = {}
    for m in c:
        if m.tag in ("method", "field"):
            members[m.get("name")] = ver(m.get("since") or c.get("since"))
    api[c.get("name")] = {"since": ver(c.get("since")), "members": members,
                          "supers": [(e.get("name"), ver(e.get("since") or c.get("since")))
                                     for e in c if e.tag in ("extends", "implements")]}

own_super = {}
refs = {}   # (owner, member) -> set(our classes)
files = glob.glob(os.path.join(classes_dir, "**", "*.class"), recursive=True)
for f in files:
    out = subprocess.run([JAVAP, "-v", "-p", f], capture_output=True, text=True).stdout
    name = re.search(r"this_class: #\d+\s+// (\S+)", out).group(1)
    sup = re.search(r"super_class: #\d+\s+// (\S+)", out).group(1)
    ifaces = re.findall(r"^interfaces: .*", out, re.M)
    own_super[name] = [sup]
    for m in re.finditer(r"= (Methodref|InterfaceMethodref|Fieldref)\s+\S+\s+// (\S+?)\.(\S+?):(\S+)", out):
        kind, owner, member, desc = m.groups()
        member = member.strip('"')
        key = member + desc if kind != "Fieldref" else member
        refs.setdefault((owner, key), set()).add(name.split("/")[-1])
    for m in re.finditer(r"= Class\s+#\d+\s+// \"?(\[*L?)([\w/$]+);?\"?", out):
        refs.setdefault((m.group(2), None), set()).add(name.split("/")[-1])

def lookup(owner, key, seen=None):
    """The Android API level a class member is available from (taking inheritance into account)."""
    seen = seen or set()
    if owner in seen:
        return None
    seen.add(owner)
    if owner in own_super:
        best = None
        for s in own_super[owner]:
            v = lookup(s, key, seen)
            if v is not None:
                best = v if best is None else min(best, v)
        return best
    c = api.get(owner)
    if c is None:
        return None
    if key in c["members"]:
        return max(c["since"], c["members"][key])
    best = None
    for s, since in c["supers"]:
        v = lookup(s, key, seen)
        if v is not None:
            v = max(v, since)
            best = v if best is None else min(best, v)
    return best

bad, unknown = [], []
for (owner, key), users in sorted(refs.items(), key=lambda x: (x[0][0], x[0][1] or "")):
    if owner in own_super or owner.startswith("com/hometv"):
        if key is None:
            continue
    if key is None:
        c = api.get(owner)
        if c is None:
            if not owner.startswith(("com/hometv",)):
                unknown.append(owner)
        elif c["since"] > MIN:
            bad.append((c["since"], owner, "(class)", users))
        continue
    v = lookup(owner, key)
    if v is None:
        if owner.startswith(("android/", "java/", "javax/", "dalvik/")):
            unknown.append(owner + "." + key)
        continue
    if v > MIN:
        bad.append((v, owner, key, users))
print("Classes checked: %d, platform references: %d" % (len(files), len(refs)))
print("Require Android newer than API %d: %d" % (MIN, len(bad)))
for v, owner, key, users in sorted(bad):
    print("  API %-4g %s.%s   <- %s" % (v, owner.split("/")[-1], key, ", ".join(sorted(users))))
if unknown:
    print("Not found in api-versions.xml:", sorted(set(unknown))[:20])
