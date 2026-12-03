"""The canonical set of IANA time-zone names that inputs may use.

Names are checked against the zone list shipped in the **pinned PyPI ``tzdata``
package** (``pyproject.toml``), never against the host's ``/usr/share/zoneinfo``.
That makes validation reproducible across macOS, Linux and slim containers, and
it avoids two traps of ``zoneinfo.ZoneInfo(name)``:

- on a case-insensitive filesystem (default macOS), ``ZoneInfo("AFRICA/CASABLANCA")``
  resolves, while it fails on Linux;
- the host database may be missing or a different version.

This module only answers "is this an exact, known zone name?". It never converts
dates or times, and no ``ZoneInfo`` object is created: all Fortis dates stay local
calendar dates, as before.

If ``tzdata`` is missing or its zone list is empty, validation raises
``TimeZoneDatabaseUnavailableError`` (a ``RuntimeError``, not a validation error),
because the deployment is broken, not the input.
"""

from __future__ import annotations

import functools
import importlib.metadata
import importlib.resources

__all__ = [
    "TimeZoneDatabaseUnavailableError",
    "available_time_zones",
    "time_zone_database_version",
]


class TimeZoneDatabaseUnavailableError(RuntimeError):
    """The pinned ``tzdata`` package is not installed or has no zone list."""


def _read_zone_list() -> str:
    try:
        return importlib.resources.files("tzdata").joinpath("zones").read_text(encoding="utf-8")
    except (ModuleNotFoundError, FileNotFoundError, OSError) as error:
        raise TimeZoneDatabaseUnavailableError(
            "The 'tzdata' package is required for time-zone validation; install the fortis-ai "
            "package with its dependencies (pip install -e '.[test]')."
        ) from error


@functools.cache
def available_time_zones() -> frozenset[str]:
    """Exact zone names from the pinned ``tzdata`` package (read once, then cached)."""
    zones = frozenset(line.strip() for line in _read_zone_list().splitlines() if line.strip())
    if not zones:
        raise TimeZoneDatabaseUnavailableError("The 'tzdata' zone list is empty.")
    return zones


def time_zone_database_version() -> str:
    """Version of the installed ``tzdata`` package, e.g. ``"2026.6"``."""
    try:
        return importlib.metadata.version("tzdata")
    except importlib.metadata.PackageNotFoundError as error:
        raise TimeZoneDatabaseUnavailableError("The 'tzdata' package is not installed.") from error
