"""Read-only capacity estimates for stopped, isolated rehearsal media."""

from collections import Counter, defaultdict
from dataclasses import dataclass
import json
import os
from pathlib import Path
import stat
import sys


DATABASES = ("S", "C", "M")
SIDECARS = ("wal", "shm", "journal")
MEDIA = ("witness", "evidence", "protected", "artifacts", "git", "backup", "temporary")
CATEGORIES = (*DATABASES, *(f"{db}_{kind}" for db in DATABASES for kind in SIDECARS), *MEDIA)
STAGES = ("backup", "restore", "verify")
MAX_DB_BYTES = 64 * 1024**2


class Hold(Exception):
    """A fixed diagnostic code. Paths and exception details stay local."""


def checked_path(value):
    path = Path(value)
    if not path.is_absolute() or ".." in path.parts:
        raise Hold("UNSUPPORTED_PATH")
    if os.name == "nt" and (path.drive.startswith("\\\\") or any(":" in part for part in path.parts[1:])):
        raise Hold("UNSUPPORTED_PATH")
    for parent in reversed(path.parents):
        if not stat.S_ISDIR(metadata(parent).st_mode):
            raise Hold("UNSUPPORTED_PATH")
    return path


def metadata(path):
    info = path.lstat()
    if stat.S_ISLNK(info.st_mode) or getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT:
        raise Hold("LINK_OR_REPARSE_POINT")
    return info


@dataclass(frozen=True)
class File:
    category: str
    device: int
    inode: int
    size: int
    allocated: int | None


def inventory(databases, media):
    if set(databases) != set(DATABASES) or set(media) != set(MEDIA):
        raise Hold("INVALID_PLAN")
    files = {}
    identities = {}

    def record(path, info, category):
        if not stat.S_ISREG(info.st_mode) or not info.st_ino or info.st_nlink < 1:
            raise Hold("FILE_METADATA_UNAVAILABLE")
        blocks = getattr(info, "st_blocks", None)
        entry = File(category, info.st_dev, info.st_ino, info.st_size, None if blocks is None else blocks * 512)
        if path in files and files[path] != entry:
            raise Hold("OVERLAPPING_OR_CHANGED_INPUT")
        identity = (entry.device, entry.inode)
        usage = (entry.size, entry.allocated)
        if identities.setdefault(identity, usage) != usage:
            raise Hold("OVERLAPPING_OR_CHANGED_INPUT")
        files[path] = entry

    for category in DATABASES:
        path = checked_path(databases[category])
        info = metadata(path)
        if info.st_size > MAX_DB_BYTES:
            raise Hold("DB_SIZE_LIMIT")
        record(path, info, category)
        for suffix in SIDECARS:
            sidecar = path.with_name(f"{path.name}-{suffix}")
            try:
                info = metadata(sidecar)
            except FileNotFoundError:
                continue
            record(sidecar, info, f"{category}_{suffix}")

    for category in MEDIA:
        roots = media[category]
        if not isinstance(roots, list):
            raise Hold("INVALID_PLAN")
        visited_dirs = set()
        for root in roots:
            path = checked_path(root)
            pending = [path]
            while pending:
                path = pending.pop()
                info = metadata(path)
                if stat.S_ISDIR(info.st_mode):
                    identity = (info.st_dev, info.st_ino)
                    if not info.st_ino or identity in visited_dirs:
                        raise Hold("OVERLAPPING_OR_CHANGED_INPUT")
                    visited_dirs.add(identity)
                    pending.extend(path.iterdir())
                else:
                    record(path, info, category)
    return tuple(files.values())


@dataclass(frozen=True)
class Volume:
    device: int
    unit: int | None
    available: int | None


def destination_volume(value):
    path = checked_path(value)
    info = metadata(path)
    if not stat.S_ISDIR(info.st_mode) or not info.st_ino:
        raise Hold("DESTINATION_UNAVAILABLE")
    available, unit = disk_space(path)
    return Volume(info.st_dev, unit, available)


def disk_space(path):
    if os.name == "nt":
        import ctypes
        from ctypes import wintypes

        # Input ancestors have already been checked for reparse points.
        kernel = ctypes.windll.kernel32
        if kernel.GetDriveTypeW(path.anchor) != 3:  # DRIVE_FIXED
            return None, None
        free = ctypes.c_ulonglong()
        has_free = kernel.GetDiskFreeSpaceExW(str(path), ctypes.byref(free), None, None)
        sectors, sector_size, unused_free, unused_total = (wintypes.DWORD() for _ in range(4))
        has_unit = kernel.GetDiskFreeSpaceW(
            path.anchor, ctypes.byref(sectors), ctypes.byref(sector_size),
            ctypes.byref(unused_free), ctypes.byref(unused_total),
        )
        return free.value if has_free else None, sectors.value * sector_size.value if has_unit else None
    try:
        usage = os.statvfs(path)
    except OSError:
        return None, None
    available = None if usage.f_flag & os.ST_RDONLY else usage.f_bavail * usage.f_frsize
    return available, usage.f_frsize


def rounded(size, unit):
    return (size + unit - 1) // unit * unit


def usage(entries):
    unique = {(entry.device, entry.inode): entry for entry in entries}
    return {
        "file_names": len(entries),
        "unique_files": len(unique),
        "logical_bytes": sum(entry.size for entry in unique.values()),
        "allocated_file_bytes": (
            sum(entry.allocated for entry in unique.values())
            if all(entry.allocated is not None for entry in unique.values()) else None
        ),
    }


def estimate(files, allocations, volume_probe):
    if not isinstance(allocations, list) or not allocations:
        raise Hold("INVALID_PLAN")
    volumes = {}
    samples = {}
    unknown_destinations = set()
    covered = set()
    peaks = defaultdict(Counter)
    copy_categories = defaultdict(set)
    unknown_unit = set()

    for item in allocations:
        first = STAGES.index(item["from"])
        last = STAGES.index(item["through"])
        active = STAGES[first:last + 1]
        if not active:
            raise Hold("INVALID_PLAN")
        covered.update(active)
        kind = item["kind"]
        common = {"from", "through", "destination", "kind"}
        if kind == "copy" and set(item) == common | {"categories"}:
            selected = item["categories"]
            if not isinstance(selected, list) or not selected or not set(selected) <= set(CATEGORIES):
                raise Hold("INVALID_PLAN")
            selected = set(selected)
            sizes = [entry.size for entry in files if entry.category in selected]
            if not sizes:
                raise Hold("INVALID_PLAN")
        elif kind in ("scratch", "reserve") and set(item) == common | {"bytes"}:
            if type(item["bytes"]) is not int or item["bytes"] <= 0:
                raise Hold("INVALID_PLAN")
            sizes = [item["bytes"]]
        else:
            raise Hold("INVALID_PLAN")

        destination = item["destination"]
        if destination not in samples:
            try:
                samples[destination] = volume_probe(destination)
            except (Hold, OSError):
                samples[destination] = None
        volume = samples[destination]
        if volume is None:
            unknown_destinations.update(active)
            continue
        volumes.setdefault(volume.device, []).append(volume.available)
        for stage in active:
            key = (stage, volume.device)
            if kind == "copy":
                copy_categories[key].update(selected)
            if volume.unit:
                peaks[key][kind] += sum(rounded(size, volume.unit) for size in sizes)
            else:
                peaks[key][kind] += 0
                unknown_unit.add(key)

    if covered != set(STAGES):
        raise Hold("INVALID_PLAN")

    return peaks, volumes, copy_categories, unknown_unit, unknown_destinations


def inspect(plan, *, volume_probe=destination_volume):
    """Return diagnostics with fixed labels only. This is a capacity snapshot."""
    try:
        if set(plan) != {"databases", "media", "allocations"}:
            raise Hold("INVALID_PLAN")
        files = inventory(plan["databases"], plan["media"])
        peaks, capacity, copy_categories, unknown_unit, unknown_destinations = estimate(
            files, plan["allocations"], volume_probe,
        )
    except Hold as failure:
        return {"status": "HOLD", "reason": str(failure)}
    except OSError:
        return {"status": "HOLD", "reason": "INVENTORY_UNAVAILABLE"}
    except (ValueError, TypeError, KeyError, AttributeError):
        return {"status": "HOLD", "reason": "INVALID_PLAN"}

    devices = sorted({entry.device for entry in files} | set(capacity))
    labels = {device: f"volume_{index}" for index, device in enumerate(devices, 1)}
    checks = []
    for stage in STAGES:
        for device in devices:
            key = (stage, device)
            if key not in peaks:
                continue
            samples = capacity[device]
            available = min(samples) if all(value is not None and value >= 0 for value in samples) else None
            components = None if key in unknown_unit else dict(peaks[key])
            required = None if components is None else sum(components.values())
            check = diagnosis(stage, labels[device], required, available)
            checks.append({**check, "components_bytes": components,
                           "copy_categories": sorted(copy_categories[key])})
        if stage in unknown_destinations:
            checks.append(diagnosis(stage, None, None, None))

    by_volume = defaultdict(list)
    by_category = defaultdict(list)
    for entry in files:
        by_volume[entry.device].append(entry)
        by_category[entry.category].append(entry)
    return {
        "status": "HOLD" if any(check["reason"] for check in checks) else "CAPACITY_OK",
        "inventory": {
            "categories": {category: usage(by_category[category]) for category in CATEGORIES},
            "volumes": {labels[device]: usage(by_volume[device]) for device in devices},
        },
        "stages": checks,
    }


def diagnosis(stage, volume, required, available):
    shortfall = None if required is None or available is None else max(0, required - available)
    if volume is None:
        reason = "DESTINATION_UNAVAILABLE"
    elif required is None:
        reason = "ALLOCATION_UNIT_UNAVAILABLE"
    elif available is None:
        reason = "FREE_SPACE_UNAVAILABLE"
    else:
        reason = "INSUFFICIENT_SPACE" if shortfall else None
    return {
        "stage": stage, "volume": volume, "required_bytes": required,
        "available_bytes": available, "shortfall_bytes": shortfall, "reason": reason,
    }


def main():
    try:
        result = inspect(json.load(sys.stdin))
    except (ValueError, OSError, RecursionError):
        result = {"status": "HOLD", "reason": "INVALID_PLAN"}
    print(json.dumps(result, sort_keys=True))
    return 2 if result["status"] == "HOLD" else 0


if __name__ == "__main__":
    sys.exit(main())
