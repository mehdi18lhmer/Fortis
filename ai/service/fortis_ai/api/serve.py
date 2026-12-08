"""Production launcher for the private AI service (container image, ADR 0019).

``uvicorn --host ::`` listens on IPv6 only, because asyncio sets IPV6_V6ONLY on the socket. Railway's private
network uses IPv6, while a Java client may try IPv4 first. This opens ONE dual-stack socket (IPv6 and IPv4)
on ``PORT`` and hands it to uvicorn, so both work. Local development keeps using the uvicorn command in app.py.

    python -m fortis_ai.api.serve
"""

from __future__ import annotations

import os
import socket

import uvicorn


def dual_stack_socket(port: int) -> socket.socket:
    sock = socket.socket(socket.AF_INET6, socket.SOCK_STREAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, 0)
    sock.bind(("::", port))
    return sock


def main() -> None:
    port = int(os.environ.get("PORT", "8001"))
    config = uvicorn.Config("fortis_ai.api.app:create_app", factory=True, proxy_headers=False)
    uvicorn.Server(config).run(sockets=[dual_stack_socket(port)])


if __name__ == "__main__":
    main()
