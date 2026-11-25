"""Install the exact disposable protocol-client dependency tree under build/."""
import pathlib
import shutil
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[2]


def main():
    source = pathlib.Path(__file__).resolve().with_name("paper-client")
    destination = ROOT / "build" / "stock-flow" / "paper-client"
    destination.mkdir(parents=True, exist_ok=True)
    for filename in ("package.json", "package-lock.json"):
        shutil.copy2(source / filename, destination / filename)
    npm = shutil.which("npm.cmd") or shutil.which("npm")
    if npm is None:
        raise SystemExit("Install npm and put it on PATH to prepare the stock-flow client")
    subprocess.run([npm, "ci", "--ignore-scripts", "--no-audit", "--no-fund"], cwd=destination, check=True)


if __name__ == "__main__":
    main()
