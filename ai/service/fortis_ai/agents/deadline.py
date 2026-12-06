"""A time budget for one agent request (ARCHITECTURE.md §3.5 "latency budgets", §11.3 "explicit time limits").

The backend gives up on an agent call after its own HTTP read timeout (the price lookup: 150 s,
``fortis.research.lookup-timeout``) and then retries the job. Without a budget here, the first attempt keeps
running after the backend stopped waiting, and pays for Groq and search calls nobody will read.

How it is enforced, and what it does NOT guarantee:

- Before each blocking step (a Groq call, a round of web searches, a page fetch) the caller asks whether
  enough time is left for that step. If not, the request stops with ``DeadlineExceeded``.
- A Groq call gets a per-request timeout of at most the time left, and the lookup's client has its SDK retries
  turned off (a retry would start a new full timeout).
- Web requests have their own timeout: 10 s for SearXNG, Exa (``tools/web_search.EXA_TIMEOUT_SECONDS``; exa-py's
  default would be 600 s) and page fetches.
- A step that has already started is NOT interrupted. Python cannot safely cancel a blocking socket call. A
  step can overrun its timeout, because:
  - these timeouts (urllib, ``requests``, httpx for Groq) apply to connecting and to each read, not to a whole
    request: a server that trickles its answer can take longer;
  - DNS resolution is not covered by them.
- **Web-server queue time is not counted.** The budget starts when the request handler runs. Time spent before that
  (on the network, or waiting for a free worker thread: FastAPI runs this route in its thread pool) counts against
  the backend's 150 s, but not against this budget.

So this is a budget with checkpoints, **not a hard limit**, and not an end-to-end deadline. The default leaves room
below the backend's timeout for one step to overrun and for a short wait in the queue.

The clock is injectable so tests control time without sleeping.
"""

from __future__ import annotations

import time
from collections.abc import Callable

# The stable code the API returns (HTTP 503, like the other "retry later" codes).
DEADLINE_EXCEEDED = "LOOKUP_DEADLINE_EXCEEDED"


class DeadlineExceeded(RuntimeError):
    """Not enough time is left to start the next step. ``step`` names it (a safe code, for logs)."""

    def __init__(self, step: str):
        super().__init__(step)
        self.step = step


class Deadline:
    """``seconds`` from now on ``clock`` (``time.monotonic`` by default)."""

    def __init__(self, seconds: float, *, clock: Callable[[], float] = time.monotonic):
        if not seconds > 0:
            raise ValueError("a deadline needs a positive number of seconds")
        self._clock = clock
        self._end = clock() + seconds

    def remaining(self) -> float:
        return max(0.0, self._end - self._clock())

    def expired(self) -> bool:
        return self.remaining() <= 0.0

    def require(self, step: str, needed_seconds: float = 0.0) -> None:
        """Raise ``DeadlineExceeded`` unless more than ``needed_seconds`` are left to start ``step``."""
        if self.remaining() <= max(0.0, needed_seconds):
            raise DeadlineExceeded(step)

    def timeout(self, cap_seconds: float) -> float:
        """The per-call timeout to use: ``cap_seconds`` or less, never past the deadline."""
        return min(cap_seconds, self.remaining())
