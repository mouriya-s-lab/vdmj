import json
import pathlib
import re
import sys

FAMILIES = (
    "com.fujitsu.vdmj.ast.", "com.fujitsu.vdmj.tc.", "com.fujitsu.vdmj.in.", "com.fujitsu.vdmj.po.",
    "com.fujitsu.vdmj.mapper.", "com.fujitsu.vdmj.plugins.", "com.fujitsu.vdmj.debug.", "annotations.",
    "quickcheck.annotations.", "quickcheck.strategies.", "smtlib.solvers.",
)
EXTRA = {"com.fujitsu.vdmj.values.TokenValue", "com.fujitsu.vdmj.config.Properties"}
REGISTRIES = (".mappings", ".strategies", ".annotations", ".plugins", ".commands", ".solvers")

out = pathlib.Path(sys.argv[1])
every = set()
listed = set()
resources = set()
for root in map(pathlib.Path, sys.argv[2:]):
    for path in root.rglob("*"):
        name = path.relative_to(root).as_posix()
        if path.is_dir() or name.startswith("META-INF/"):
            continue
        if path.suffix == ".class":
            every.add(name[:-6].replace("/", "."))
            continue
        resources.add(name)
        if path.suffix not in REGISTRIES:
            continue
        source = target = ""
        for text in map(str.strip, path.read_text().splitlines()):
            if m := re.match(r"package\s+(\S+)\s+to\s+([^\s;]+)", text):
                source, target = m.groups()
            elif m := re.match(r"map\s+([\w$.]+)\s*\{[^}]*\}\s*to\s+([\w$.]+)", text):
                listed |= {m[1], f"{source}.{m[1]}", m[2], f"{target}.{m[2]}"}
            elif m := re.match(r"unmapped\s+([\w$.]+)", text):
                listed.add(m[1])
            elif not text.startswith("#"):
                listed.add(text.split("=")[-1].strip())

names = {n for n in every if n.startswith(FAMILIES) and ".visitors." not in n and not re.search(r"\$\d", n)}
names |= {n for n in every if "." not in n or n.endswith("StreamReader")}
names |= (listed | EXTRA) & every
out.write_text(json.dumps({
    "reflection": [
        {"type": n, "allDeclaredConstructors": True, "allDeclaredMethods": True, "allPublicMethods": True,
         "allDeclaredFields": True, "allPublicFields": True}
        for n in sorted(names)
    ],
    "resources": [{"glob": n} for n in sorted(resources)],
}))
print(len(names), "classes and", len(resources), "resources registered")
