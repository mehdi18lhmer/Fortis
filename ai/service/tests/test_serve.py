"""The container launcher accepts IPv6 and IPv4 on one socket (fortis_ai/api/serve.py, ADR 0019)."""

import socket

from fortis_ai.api.serve import dual_stack_socket


def test_dual_stack_socket_accepts_ipv4_and_ipv6():
    sock = dual_stack_socket(0)
    try:
        assert sock.getsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY) == 0
        sock.listen()
        port = sock.getsockname()[1]
        for family, host in ((socket.AF_INET, "127.0.0.1"), (socket.AF_INET6, "::1")):
            with socket.socket(family, socket.SOCK_STREAM) as client:
                client.settimeout(2)
                client.connect((host, port))
                accepted, _ = sock.accept()
                accepted.close()
    finally:
        sock.close()
