"""Download the fixed Paper API for the disposable observer, outside runtime dependencies."""
import hashlib
import pathlib
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[2]

VERSION = "26.2.build.92-stable"
SHA256 = "31103ce20aec0e375e13c3b461ecd15e8fe0ce6b975986efc71064642453b241"
URL = f"https://repo.papermc.io/repository/maven-public/io/papermc/paper/paper-api/{VERSION}/paper-api-{VERSION}.jar"


def main():
    destination = ROOT / "build" / "stock-flow" / "paper-api"
    destination.mkdir(parents=True, exist_ok=True)
    artifact = destination / f"paper-api-{VERSION}.jar"
    if artifact.is_file():
        actual = hashlib.sha256(artifact.read_bytes()).hexdigest()
    else:
        with urllib.request.urlopen(URL, timeout=60) as response:
            data = response.read()
        actual = hashlib.sha256(data).hexdigest()
        if actual == SHA256:
            artifact.write_bytes(data)
    if actual != SHA256:
        raise SystemExit(f"Paper API checksum mismatch: expected {SHA256}, got {actual}")
    print(f"Paper API {VERSION} sha256={actual}")


if __name__ == "__main__":
    main()
