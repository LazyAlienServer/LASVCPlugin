"""Download the fixed Paper API for the disposable observer, outside runtime dependencies."""
import hashlib
import pathlib
import urllib.request
from run import ROOT, require

VERSION = "26.2.build.92-stable"
SHA256 = "31103ce20aec0e375e13c3b461ecd15e8fe0ce6b975986efc71064642453b241"
URL = f"https://repo.papermc.io/repository/maven-public/io/papermc/paper/paper-api/{VERSION}/paper-api-{VERSION}.jar"


def main():
    destination = ROOT / "build" / "w08-probe" / "paper-api"
    destination.mkdir(parents=True, exist_ok=True)
    with urllib.request.urlopen(URL + ".sha256", timeout=30) as response:
        expected = response.read().decode("ascii").strip().split()[0]
    artifact = destination / f"paper-api-{VERSION}.jar"
    if not artifact.exists():
        with urllib.request.urlopen(URL, timeout=60) as response:
            artifact.write_bytes(response.read())
    actual = hashlib.sha256(artifact.read_bytes()).hexdigest()
    require(actual == expected == SHA256, "Paper API pinned/repository checksum mismatch")
    print(f"Paper API {VERSION} sha256={actual}")


if __name__ == "__main__":
    main()
