"""Check the candidate's packaged and actually mapped AArch64 assets."""

import argparse
from hashlib import file_digest, sha256
from io import BytesIO
from pathlib import Path
from struct import unpack_from
from zipfile import ZipFile


ARTIFACTS = (
    ("tree-sitter", "0.25.3"),
    ("tree-sitter-typescript", "0.23.2"),
)
FIXTURE = "BOOT-INF/classes/rei-probe/distribution.ts"
PROBE_CLASS = "BOOT-INF/classes/dev/mikoto2000/rei/probe/TypeScriptDistributionProbe.class"
CONFIG = "BOOT-INF/classes/application.yaml"


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def digest(data):
    return sha256(data).hexdigest()


def packaged_assets(jar):
    for artifact, version in ARTIFACTS:
        nested_path = f"BOOT-INF/lib/{artifact}-{version}.jar"
        nested_jar = jar.read(nested_path)
        print(f"{nested_path} sha256={digest(nested_jar)}")
        with ZipFile(BytesIO(nested_jar)) as library:
            filename = f"aarch64-linux-gnu-{artifact}.so"
            native = library.read(f"lib/{filename}")
            require(native[:6] == b"\x7fELF\x02\x01", f"Expected ELF64 little-endian: {filename}")
            require(unpack_from("<HH", native, 16) == (3, 183), f"Expected ET_DYN AArch64: {filename}")
            print(f"{filename} ELF64 little-endian ET_DYN AArch64 sha256={digest(native)}")
            yield filename, digest(native)


def inspect_package(control_path, probe_path, fixture_path):
    with ZipFile(control_path) as control, ZipFile(probe_path) as probe:
        names = control.namelist()
        require(FIXTURE not in names and PROBE_CLASS not in names, "Control contains probe files")
        require(not any(name.startswith("BOOT-INF/lib/tree-sitter") for name in names),
                "Control contains Tree-sitter dependencies")
        require(probe.read(CONFIG) == control.read(CONFIG), "The packaged application config differs")
        require(b"Main-Class: org.springframework.boot.loader.launch.JarLauncher"
                in probe.read("META-INF/MANIFEST.MF"), "Expected the normal Spring Boot JarLauncher")
        require(PROBE_CLASS in probe.namelist(), "Opt-in JAR is missing the probe")
        fixture = probe.read(FIXTURE)
        require(fixture == Path(fixture_path).read_bytes(), "Fixture differs from the pinned source")
        print(f"{FIXTURE} sha256={digest(fixture)}")
        list(packaged_assets(probe))
    for label, path in (("control", control_path), ("probe", probe_path)):
        with open(path, "rb") as source:
            print(f"{label} archive_sha256={file_digest(source, 'sha256').hexdigest()}")


def inspect_loaded(jar_path, pid, home, enabled):
    cache = Path(home).resolve() / ".tree-sitter"
    mappings = Path(f"/proc/{pid}/maps").read_text(encoding="utf-8").splitlines()
    mapped_assets = set()
    for line in mappings:
        columns = line.split(maxsplit=5)
        if len(columns) == 6 and "tree-sitter" in columns[-1] and ".so" in columns[-1]:
            mapped_assets.add(columns[-1])
    if not enabled:
        require(not mapped_assets and not cache.exists(), "Inactive probe extracted or loaded a library")
        print(f"pid={pid} Tree-sitter not extracted or mapped")
        return

    with ZipFile(jar_path) as jar:
        for name, expected in packaged_assets(jar):
            matching = [Path(path) for path in mapped_assets if Path(path).name == name]
            require(len(matching) == 1, f"Expected one live library mapping for {name}")
            path = matching[0].resolve()
            require(path.is_relative_to(cache), f"Library was loaded outside the isolated cache: {path}")
            require(digest(path.read_bytes()) == expected, f"Mapped library differs from packaged ELF: {name}")
            print(f"pid={pid} mapped={path} sha256={expected}")


def log_config(jar_path, destination):
    with ZipFile(jar_path) as jar:
        config = jar.read("BOOT-INF/classes/logback-spring.xml")
    marker = b"%logger{36}"
    require(config.count(marker) == 1, "Cannot identify the candidate's log layout")
    Path(destination).write_bytes(config.replace(marker, b"[%thread] %logger{36}"))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("check", choices=("package", "loaded", "log-config"))
    parser.add_argument("inputs", nargs="+")
    args = parser.parse_args()
    if args.check == "package" and len(args.inputs) == 3:
        inspect_package(*args.inputs)
    elif args.check == "loaded" and len(args.inputs) == 4 and args.inputs[-1] in ("true", "false"):
        inspect_loaded(*args.inputs[:3], args.inputs[-1] == "true")
    elif args.check == "log-config" and len(args.inputs) == 2:
        log_config(*args.inputs)
    else:
        parser.error("expected package CONTROL PROBE FIXTURE, loaded JAR PID HOME BOOL, or log-config JAR XML")


if __name__ == "__main__":
    main()
