"""Choose the full Hermes gateway or its standalone, authenticated loopback adapter."""
import asyncio
import errno
import os
from pathlib import Path
import signal
import site
import socket
import sys
import tempfile

site.addsitedir(os.environ["HERMES_SITE"])
home = Path(os.environ["HERMES_HOME"])
marker = home / ".xiaoxing-api-only"


def supports_control_socket():
    # The gateway requires a filesystem Unix socket. Only fall back for unsupported
    # socket operations, never hide a bad configuration or a port conflict.
    with tempfile.TemporaryDirectory(dir=home, prefix="s") as folder:
        try:
            with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as sock:
                sock.bind(os.path.join(folder, "s"))
                sock.listen(1)
        except OSError as exc:
            if exc.errno not in (errno.EPERM, errno.EACCES, errno.EOPNOTSUPP, errno.EAFNOSUPPORT):
                raise
            print("无法使用本地控制套接字，启用 API 兼容模式", exc)
            return False
    return True


async def serve_api():
    from hermes_cli.env_loader import load_hermes_dotenv
    key = os.environ["API_SERVER_KEY"]
    load_hermes_dotenv(hermes_home=home)
    os.environ["API_SERVER_KEY"] = key
    from gateway.config import PlatformConfig
    from gateway.platforms.api_server import APIServerAdapter

    stop = asyncio.Event()
    loop = asyncio.get_running_loop()
    for sig in (signal.SIGTERM, signal.SIGINT):
        loop.add_signal_handler(sig, stop.set)
    adapter = APIServerAdapter(PlatformConfig(enabled=True, extra={
        "host": "127.0.0.1", "port": 8642, "key": key}))
    if not await adapter.connect():
        raise RuntimeError("Hermes API Server failed to start")
    try:
        await stop.wait()
    finally:
        await adapter.disconnect()


if __name__ == "__main__":
    sys.argv[0] = "hermes"
    if supports_control_socket():
        marker.unlink(missing_ok=True)
        from hermes_cli.main import main
        sys.exit(main())
    marker.touch()
    asyncio.run(serve_api())
