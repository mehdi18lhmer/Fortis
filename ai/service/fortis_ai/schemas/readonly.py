"""A read-only ``dict`` for mappings inside frozen results.

``types.MappingProxyType`` was considered first. It is read-only, but it can't be
pickled or deep-copied, so ``copy.deepcopy`` and ``dataclasses.asdict`` fail on any
result that contains one. ``dataclasses.asdict`` is what FastAPI's encoder uses for
dataclasses, so that would break the future JSON boundary.

``ReadOnlyDict`` stays a real ``dict``: reads, equality with plain dicts, ordered
iteration, ``isinstance(x, dict)``, ``json.dumps``, ``dataclasses.asdict``,
``copy.deepcopy`` and ``pickle`` all work. Every ordinary write raises ``TypeError``.

Like ``frozen=True`` dataclasses (which ``object.__setattr__`` can bypass), it guards
against accidental mutation, not a deliberate bypass such as calling
``dict.__setitem__`` directly. It is **not hashable**, like ``dict``.
"""

from __future__ import annotations

import copy
from typing import Any, NoReturn, TypeVar

__all__ = ["ReadOnlyDict"]

_K = TypeVar("_K")
_V = TypeVar("_V")


class ReadOnlyDict(dict[_K, _V]):
    __slots__ = ()

    def _read_only(self, *args: Any, **kwargs: Any) -> NoReturn:
        raise TypeError(f"{type(self).__name__} is read-only.")

    __setitem__ = _read_only
    __delitem__ = _read_only
    __ior__ = _read_only
    clear = _read_only
    pop = _read_only
    popitem = _read_only
    setdefault = _read_only
    update = _read_only

    def __reduce__(self) -> tuple[type[ReadOnlyDict[_K, _V]], tuple[dict[_K, _V]]]:
        # Rebuild from a plain dict, so unpickling never calls the blocked __setitem__.
        return (type(self), (dict(self),))

    def __copy__(self) -> ReadOnlyDict[_K, _V]:
        return self

    def __deepcopy__(self, memo: dict[int, Any]) -> ReadOnlyDict[_K, _V]:
        return type(self)(copy.deepcopy(dict(self), memo))

    def __repr__(self) -> str:
        return f"{type(self).__name__}({dict.__repr__(self)})"
