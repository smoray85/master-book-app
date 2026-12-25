"""Run after changing anything in site/web: raises the version and records each file's fingerprint."""
import hashlib, json, pathlib, sys
d = pathlib.Path(__file__).resolve().parent.parent / "site/web"
m = d / "version.json"
old = json.loads(m.read_text()) if m.exists() else {"v": 0, "shell": 1}
files = {f.name: hashlib.sha256(f.read_bytes()).hexdigest() for f in sorted(d.iterdir()) if f.name != "version.json"}
if files != old.get("files"):
    shell = int(sys.argv[1]) if len(sys.argv) > 1 else old["shell"]
    m.write_text(json.dumps({"v": old["v"] + 1, "shell": shell, "files": files}, indent=1) + "\n")
print("screens version", json.loads(m.read_text())["v"])
