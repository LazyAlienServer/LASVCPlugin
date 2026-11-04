"""Install the exact disposable protocol-client dependency tree under build/."""
import shutil
import subprocess
from run import ROOT


def main():
    source = ROOT / "tools" / "w08-probe" / "paper-client"
    destination = ROOT / "build" / "w08-probe" / "paper-client"
    destination.mkdir(parents=True, exist_ok=True)
    for filename in ("package.json", "package-lock.json"):
        shutil.copy2(source / filename, destination / filename)
    subprocess.run([shutil.which("npm.cmd") or shutil.which("npm"), "ci", "--ignore-scripts", "--no-audit", "--no-fund"],
                   cwd=destination, check=True)


if __name__ == "__main__":
    main()
