"""AntiGem VFX Studio MCP server package.

Extends __path__ to include the installed PyPI `mcp` package directory (if present)
so `fastmcp` imports like `from mcp.server.lowlevel.server import ...` resolve
cleanly without colliding with the local `mcp/` directory layout.
"""

from __future__ import annotations

import os
import sys
from pathlib import Path

_THIS_DIR = str(Path(__file__).resolve().parent)
_ENGINE_DIR = str(Path(__file__).resolve().parent.parent)

for _base in sys.path:
    if not _base:
        continue
    _resolved_base = os.path.abspath(_base)
    if _resolved_base == _ENGINE_DIR:
        continue
    _candidate = os.path.join(_resolved_base, "mcp")
    if os.path.isdir(_candidate) and os.path.abspath(_candidate) != _THIS_DIR:
        if _candidate not in __path__:
            __path__.append(_candidate)

# Also re-export commonly used symbols from the installed `mcp` package if present.
_PYPI_INIT = next(
    (
        Path(p) / "__init__.py"
        for p in __path__
        if os.path.abspath(p) != _THIS_DIR and (Path(p) / "__init__.py").is_file()
    ),
    None,
)
if _PYPI_INIT is not None:
    try:
        exec(compile(_PYPI_INIT.read_text(encoding="utf-8"), str(_PYPI_INIT), "exec"), globals())
    except Exception:
        pass
