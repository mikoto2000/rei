"""Read-only capacity estimates for stopped, isolated rehearsal media."""

from collections import Counter, defaultdict
from dataclasses import dataclass
import errno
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
REQUIRED_MEDIA = (*DATABASES, "witness")
OCCUPANCY_ONLY = {"backup", "temporary"}
MAX_DB_BYTES = 64 * 1024**2


class Hold(Exception):
    """A fixed diagnostic code. Paths and exception details stay local."""

    def __init__(self, reason, **details):
        super().__init__(reason)
        self.details = details


def checked_path(value):
    if not isinstance(value, str) or "\0" in value:
        raise Hold("UNSUPPORTED_PATH")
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


def database_metadata(path, category):
    info = metadata(path)
    if not stat.S_ISREG(info.st_mode):
        raise Hold("DB_MEDIA_NOT_REGULAR", categories=[category])
    return info


@dataclass(frozen=True)
class File:
    category: str
    device: int
    inode: int
    size: int
    allocated: int | None
    directory: bool = False


def inventory(databases, media):
    if set(databases) != set(DATABASES) or set(media) != set(MEDIA):
        raise Hold("INVALID_PLAN")
    files = {}
    identities = {}

    def record(path, info, category):
        directory = stat.S_ISDIR(info.st_mode)
        if not (directory or stat.S_ISREG(info.st_mode)) or not info.st_ino or info.st_nlink < 1:
            raise Hold("FILE_METADATA_UNAVAILABLE")
        blocks = getattr(info, "st_blocks", None)
        entry = File(category, info.st_dev, info.st_ino, info.st_size, None if blocks is None else blocks * 512,
                     directory)
        if path in files and files[path] != entry:
            raise Hold("OVERLAPPING_OR_CHANGED_INPUT")
        identity = (entry.device, entry.inode)
        usage = (entry.size, entry.allocated)
        if identities.setdefault(identity, usage) != usage:
            raise Hold("OVERLAPPING_OR_CHANGED_INPUT")
        files[path] = entry

    for category in DATABASES:
        path = checked_path(databases[category])
        info = database_metadata(path, category)
        if info.st_size > MAX_DB_BYTES:
            raise Hold("DB_SIZE_LIMIT")
        record(path, info, category)
        for suffix in SIDECARS:
            sidecar_category = f"{category}_{suffix}"
            sidecar = path.with_name(f"{path.name}-{suffix}")
            try:
                info = database_metadata(sidecar, sidecar_category)
            except FileNotFoundError:
                continue
            record(sidecar, info, sidecar_category)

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
                record(path, info, category)
                if stat.S_ISDIR(info.st_mode):
                    identity = (info.st_dev, info.st_ino)
                    if not info.st_ino or identity in visited_dirs:
                        raise Hold("OVERLAPPING_OR_CHANGED_INPUT")
                    visited_dirs.add(identity)
                    pending.extend(path.iterdir())
    return tuple(files.values())


@dataclass(frozen=True)
class Volume:
    device: int
    unit: int | None
    available: int | None
    inode_mode: str = "NOT_APPLICABLE"
    available_inodes: int | None = None


def destination_volume(value):
    try:
        path = checked_path(value)
        info = metadata(path)
    except (Hold, NotADirectoryError):
        raise Hold("INVALID_DESTINATION") from None
    if not stat.S_ISDIR(info.st_mode):
        raise Hold("INVALID_DESTINATION")
    if not info.st_ino:
        raise Hold("DESTINATION_UNAVAILABLE")
    return Volume(info.st_dev, *disk_space(path))


def disk_space(path):
    if os.name == "nt":
        import ctypes
        from ctypes import wintypes

        # Input ancestors have already been checked for reparse points.
        kernel = ctypes.windll.kernel32
        if kernel.GetDriveTypeW(path.anchor) != 3:  # DRIVE_FIXED
            raise Hold("DESTINATION_FILESYSTEM_UNSUPPORTED")
        free = ctypes.c_ulonglong()
        has_free = kernel.GetDiskFreeSpaceExW(str(path), ctypes.byref(free), None, None)
        sectors, sector_size, unused_free, unused_total = (wintypes.DWORD() for _ in range(4))
        has_unit = kernel.GetDiskFreeSpaceW(
            path.anchor, ctypes.byref(sectors), ctypes.byref(sector_size),
            ctypes.byref(unused_free), ctypes.byref(unused_total),
        )
        unit = sectors.value * sector_size.value if has_unit else None
        return unit, free.value if has_free else None, "NOT_APPLICABLE", None
    if sys.platform != "linux":
        raise Hold("DESTINATION_FILESYSTEM_UNSUPPORTED")
    try:
        usage = os.statvfs(path)
    except OSError as failure:
        if failure.errno in (errno.ENOSYS, errno.ENOTSUP):
            raise Hold("DESTINATION_FILESYSTEM_UNSUPPORTED") from None
        return None, None, "LINUX", None
    if usage.f_flag & os.ST_RDONLY:
        raise Hold("DESTINATION_READ_ONLY")
    total_inodes = getattr(usage, "f_files", 0)
    inodes = getattr(usage, "f_favail", -1)
    if not (0 < total_inodes < 2**64 - 1 and 0 <= inodes <= total_inodes):
        inodes = None
    return usage.f_frsize, usage.f_bavail * usage.f_frsize, "LINUX", inodes


def rounded(size, unit):
    return (size + unit - 1) // unit * unit


def usage(entries):
    directories = sum(entry.directory for entry in entries)
    entries = [entry for entry in entries if not entry.directory]
    unique = {(entry.device, entry.inode): entry for entry in entries}
    return {
        "file_names": len(entries),
        "unique_files": len(unique),
        "directories": directories,
        "logical_bytes": sum(entry.size for entry in unique.values()),
        "allocated_file_bytes": (
            sum(entry.allocated for entry in unique.values())
            if all(entry.allocated is not None for entry in unique.values()) else None
        ),
    }


def validated_allocations(files, allocations):
    if not isinstance(allocations, list) or not allocations:
        raise Hold("INVALID_PLAN")
    present = {entry.category for entry in files if not entry.directory}
    missing = set(REQUIRED_MEDIA) - present
    if missing:
        raise Hold("REQUIRED_MEDIA_MISSING", categories=sorted(missing))
    required = {entry.category for entry in files} - OCCUPANCY_ONLY
    copies = set()
    jobs = []
    for item in allocations:
        start, end = item["from"], item["through"]
        active = STAGES[STAGES.index(start):STAGES.index(end) + 1]
        if not active:
            raise Hold("INVALID_PLAN")
        kind = item["kind"]
        common = {"from", "through", "destination", "kind"}
        directory_sizes = []
        directory_budget = None
        if kind == "copy" and set(item) - {"directory_bytes_per_entry"} == common | {"categories"}:
            selected = item["categories"]
            if not isinstance(selected, list) or not set(selected) <= set(CATEGORIES) - OCCUPANCY_ONLY:
                raise Hold("INVALID_PLAN")
            if start not in STAGES[:2] or start in copies:
                raise Hold("COPY_SCHEDULE_INVALID", stage=start)
            if end != "verify":
                raise Hold("COPY_RETENTION_INCOMPLETE", stage=start)
            categories = set(selected)
            if required - categories:
                raise Hold("COPY_MEDIA_MISSING", stage=start, categories=sorted(required - categories))
            if categories - required:
                raise Hold("COPY_MEDIA_UNOBSERVED", stage=start, categories=sorted(categories - required))
            copies.add(start)
            sizes = [entry.size for entry in files if not entry.directory and entry.category in categories]
            # The new copy root has no source entry. It still takes a directory slot and blocks.
            directory_sizes = [0, *(max(entry.size, entry.allocated or 0) for entry in files
                                    if entry.directory and entry.category in categories)]
            inodes = len(sizes) + len(directory_sizes)
            directory_budget = item.get("directory_bytes_per_entry")
            if directory_budget is not None and (type(directory_budget) is not int or directory_budget <= 0):
                raise Hold("INVALID_PLAN")
        elif kind in ("scratch", "reserve") and set(item) == common | {"bytes", "inodes"}:
            byte_count, inodes = item["bytes"], item["inodes"]
            if type(byte_count) is not int or byte_count <= 0 or type(inodes) is not int or inodes < 0:
                raise Hold("INVALID_PLAN")
            categories = set()
            sizes = [byte_count]
        else:
            raise Hold("INVALID_PLAN")
        jobs.append((active, kind, item["destination"], categories, sizes, inodes,
                     directory_sizes, directory_budget))

    for stage in STAGES[:2]:
        if stage not in copies:
            raise Hold("REQUIRED_COPY_MISSING", stage=stage)
    return jobs


def estimate(files, allocations, volume_probe):
    jobs = validated_allocations(files, allocations)
    reserves = {(stage, destination) for active, kind, destination, *_ in jobs
                if kind == "reserve" and isinstance(destination, str) for stage in active}
    samples = {}
    volumes = defaultdict(list)
    destination_issues = defaultdict(set)
    peaks = defaultdict(Counter)
    copy_categories = defaultdict(set)
    inode_peaks = Counter()
    estimate_issues = defaultdict(set)

    for active, kind, destination, categories, sizes, inodes, directory_sizes, directory_budget in jobs:
        if not isinstance(destination, str):
            for stage in active:
                destination_issues[stage].add("INVALID_DESTINATION")
            continue
        if destination not in samples:
            try:
                samples[destination] = volume_probe(destination)
            except Hold as failure:
                samples[destination] = str(failure)
            except OSError:
                samples[destination] = "DESTINATION_UNAVAILABLE"
        volume = samples[destination]
        if isinstance(volume, str):
            for stage in active:
                destination_issues[stage].add(volume)
            continue
        for stage in active:
            key = (stage, volume.device)
            copy_categories[key].update(categories)
            inode_peaks[key] += inodes
            if volume.unit is None or volume.unit <= 0:
                estimate_issues[key].add("ALLOCATION_UNIT_UNAVAILABLE")
                peaks[key][kind] += 0
            else:
                peaks[key][kind] += sum(rounded(size, volume.unit) for size in sizes)
            if kind != "copy":
                continue
            if (stage, destination) not in reserves:
                estimate_issues[key].add("RESERVE_MISSING")
            if directory_budget is None:
                estimate_issues[key].add("DIRECTORY_BUDGET_UNCONFIRMED")
            elif volume.unit is not None and volume.unit > 0:
                if directory_budget < max(volume.unit, *directory_sizes):
                    estimate_issues[key].add("DIRECTORY_BUDGET_TOO_SMALL")
                else:
                    peaks[key]["directories"] += len(directory_sizes) * rounded(directory_budget, volume.unit)
    for volume in samples.values():
        if isinstance(volume, Volume):
            volumes[volume.device].append(volume)

    return peaks, volumes, copy_categories, inode_peaks, estimate_issues, destination_issues


def minimum_available(values):
    values = tuple(values)
    return min(values) if all(value is not None and value >= 0 for value in values) else None


def inspect(plan, *, volume_probe=destination_volume):
    """Return diagnostics with fixed labels only. This is a capacity snapshot."""
    try:
        if set(plan) != {"databases", "media", "allocations"}:
            raise Hold("INVALID_PLAN")
        files = inventory(plan["databases"], plan["media"])
        peaks, volumes, copy_categories, inode_peaks, estimate_issues, destination_issues = estimate(
            files, plan["allocations"], volume_probe,
        )
    except Hold as failure:
        return {"status": "HOLD", "reason": str(failure), **failure.details}
    except OSError:
        return {"status": "HOLD", "reason": "INVENTORY_UNAVAILABLE"}
    except (ValueError, TypeError, KeyError, AttributeError):
        return {"status": "HOLD", "reason": "INVALID_PLAN"}

    devices = sorted({entry.device for entry in files} | set(volumes))
    labels = {device: f"volume_{index}" for index, device in enumerate(devices, 1)}
    checks = []
    for stage in STAGES:
        for device in devices:
            key = (stage, device)
            if key not in peaks:
                continue
            samples = volumes[device]
            available = minimum_available(sample.available for sample in samples)
            issues = estimate_issues[key]
            components = None if issues else dict(peaks[key])
            required = None if components is None else sum(components.values())
            linux = any(sample.inode_mode == "LINUX" for sample in samples)
            available_inodes = minimum_available(sample.available_inodes for sample in samples)
            bytes_check, bytes_reason = availability("bytes", required, available)
            if linux:
                inode_check, inode_reason = availability("inodes", inode_peaks[key], available_inodes)
                inode_status = "OBSERVED" if available_inodes is not None else "UNOBSERVED"
            else:
                inode_check, inode_reason = availability("inodes", None, None)
                inode_reason, inode_status = None, "NOT_APPLICABLE"
            reasons = sorted(issues)
            if components is not None and bytes_reason:
                reasons.append(bytes_reason)
            elif components is None and available is None:
                reasons.append("FREE_SPACE_UNAVAILABLE")
            if inode_reason:
                reasons.append(inode_reason)
            checks.append({
                "stage": stage, "volume": labels[device],
                **bytes_check, **inode_check, "inode_status": inode_status,
                "reason": reasons[0] if reasons else None, "reasons": reasons,
                "components_bytes": components, "copy_categories": sorted(copy_categories[key]),
            })
        for reason in sorted(destination_issues[stage]):
            bytes_check, _ = availability("bytes", None, None)
            inode_check, _ = availability("inodes", None, None)
            checks.append({"stage": stage, "volume": None, **bytes_check, **inode_check,
                           "inode_status": "UNOBSERVED", "reason": reason, "reasons": [reason]})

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


def availability(unit, required, available):
    difference = None if required is None or available is None else available - required
    reason = None
    if unit == "bytes":
        if required is None:
            reason = "ALLOCATION_UNIT_UNAVAILABLE"
        elif available is None:
            reason = "FREE_SPACE_UNAVAILABLE"
        elif difference < 0:
            reason = "INSUFFICIENT_SPACE"
    elif required and available is None:
        reason = "INODE_CAPACITY_UNAVAILABLE"
    elif difference is not None and difference < 0:
        reason = "INSUFFICIENT_INODES"
    return {
        f"required_{unit}": required, f"available_{unit}": available,
        f"shortfall_{unit}": None if difference is None else max(0, -difference),
        f"remaining_{unit}": None if difference is None else max(0, difference),
    }, reason


def main():
    try:
        result = inspect(json.load(sys.stdin))
    except (ValueError, OSError, RecursionError):
        result = {"status": "HOLD", "reason": "INVALID_PLAN"}
    print(json.dumps(result, sort_keys=True))
    return 2 if result["status"] == "HOLD" else 0


if __name__ == "__main__":
    sys.exit(main())
