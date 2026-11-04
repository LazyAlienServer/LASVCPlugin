"""Read-only W08 JAR inventory. Does not load plugins or read live configuration."""
import argparse
import hashlib
import json
import pathlib
import zipfile


def inspect(path):
    data = path.read_bytes()
    with zipfile.ZipFile(path) as jar:
        names = jar.namelist()
        descriptor = json.loads(jar.read("velocity-plugin.json")) if "velocity-plugin.json" in names else None
        main = descriptor.get("main") if descriptor else None
        prefix = main.rsplit(".", 1)[0].replace(".", "/") + "/" if main else None
        return {"filename": path.name, "size": len(data), "sha256": hashlib.sha256(data).hexdigest(),
                "descriptor": descriptor,
                "bukkitDescriptor": jar.read("plugin.yml").decode("utf-8") if "plugin.yml" in names else None,
                "paperDescriptor": jar.read("paper-plugin.yml").decode("utf-8") if "paper-plugin.yml" in names else None,
                "defaultConfigs": {name: jar.read(name).decode("utf-8", errors="replace") for name in names
                                   if (name in ("config.yml", "commands.yml", "serverselector.yml")
                                       or name.endswith("/serverselector.yml")) and jar.getinfo(name).file_size < 100000},
                "buildProperties": {name: jar.read(name).decode("utf-8", errors="replace") for name in names
                                    if name.endswith(("pom.properties", "git.properties"))
                                    and ("viaversion" in name.lower() or "viabackwards" in name.lower() or "deluxehub" in name.lower())},
                "manifest": jar.read("META-INF/MANIFEST.MF").decode("utf-8") if "META-INF/MANIFEST.MF" in names else None,
                "ownClasses": [name for name in names if prefix and name.startswith(prefix) and name.endswith(".class")
                               and "/thirdparty/" not in name],
                "resources": [name for name in names if not name.endswith(("/", ".class"))
                              and not name.startswith("META-INF/") and "/" not in name]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jars", nargs="+", type=pathlib.Path)
    parser.add_argument("--output", type=pathlib.Path)
    args = parser.parse_args()
    report = {"scope": "User-supplied artifact metadata; no runtime compatibility claim",
              "artifacts": [inspect(path) for path in args.jars]}
    text = json.dumps(report, indent=2, ensure_ascii=False) + "\n"
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(text, encoding="utf-8")
        print(str(args.output))
    else:
        print(text)


if __name__ == "__main__":
    main()
