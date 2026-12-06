"""Lists a Python environment's installed distributions for Seismo (F10, D42).

Usage: python seismo_deps.py <dependencies.txt> <dependencies-direct.txt> <project root>

Writes one line per distribution, in the line format the Maven and Gradle paths use
(``pypi:<name>:whl:<version>:compile``), so dependency changes, upgrades and the known-changes catalog work the same.
The direct file lists the distributions the project declares itself (pyproject.toml and requirements*.txt).
Standard library only.
"""

import glob
import os
import re
import sys

try:
    from importlib.metadata import distributions
except ImportError:  # pragma: no cover - Python < 3.8 is not supported
    sys.exit("seismo: Python 3.8 or newer is required")

NAME = re.compile(r"^\s*([A-Za-z0-9][A-Za-z0-9._-]*)")
TOOLING = {"pip", "setuptools", "wheel", "distribute"}


def norm(name):
    return re.sub(r"[-_.]+", "-", name).lower()


def requirement_name(spec):
    if not isinstance(spec, str):
        return None
    s = spec.strip()
    if not s or s.startswith(("#", "-", "git+", "http:", "https:", "file:", ".")):
        return None
    m = NAME.match(s)
    return norm(m.group(1)) if m else None


def declared(root):
    names = set()
    own = None
    pyproject = os.path.join(root, "pyproject.toml")
    if os.path.isfile(pyproject):
        data = None
        try:
            import tomllib  # Python 3.11+
            with open(pyproject, "rb") as f:
                data = tomllib.load(f)
        except Exception:
            data = None
        if data:
            project = data.get("project", {}) or {}
            if isinstance(project.get("name"), str):
                own = norm(project["name"])
            for spec in project.get("dependencies", []) or []:
                names.add(requirement_name(spec))
            for specs in (project.get("optional-dependencies", {}) or {}).values():
                for spec in specs or []:
                    names.add(requirement_name(spec))
            for specs in (data.get("dependency-groups", {}) or {}).values():
                for spec in specs or []:
                    names.add(requirement_name(spec))
            poetry = (data.get("tool", {}) or {}).get("poetry", {}) or {}
            if isinstance(poetry.get("name"), str):
                own = own or norm(poetry["name"])
            for n in (poetry.get("dependencies", {}) or {}):
                names.add(norm(n))
            for group in (poetry.get("group", {}) or {}).values():
                for n in ((group or {}).get("dependencies", {}) or {}):
                    names.add(norm(n))
            for n in (poetry.get("dev-dependencies", {}) or {}):
                names.add(norm(n))
    for path in sorted(glob.glob(os.path.join(root, "requirements*.txt"))):
        try:
            with open(path, encoding="utf-8") as f:
                for line in f:
                    names.add(requirement_name(line.split("#", 1)[0]))
        except OSError:
            pass
    names.discard(None)
    names.discard("python")
    return names, own


def install_declared(root):
    """pip-installs [project] dependencies and all optional dependencies of a pyproject.toml without a build."""
    import subprocess
    try:
        import tomllib
    except ImportError:
        sys.exit("seismo: reading pyproject.toml needs Python 3.11 or newer (or a requirements.txt)")
    with open(os.path.join(root, "pyproject.toml"), "rb") as f:
        project = (tomllib.load(f).get("project", {}) or {})
    specs = [s for s in project.get("dependencies", []) or [] if isinstance(s, str)]
    for group in (project.get("optional-dependencies", {}) or {}).values():
        specs += [s for s in group or [] if isinstance(s, str)]
    if not specs:
        return 0
    return subprocess.call([sys.executable, "-m", "pip", "install", "-q"] + specs)


def main(argv):
    if len(argv) == 3 and argv[1] == "--install-declared":
        sys.exit(install_declared(argv[2]))
    if len(argv) != 4:
        sys.exit(__doc__)
    out, direct_out, root = argv[1], argv[2], argv[3]
    direct, own = declared(root)
    installed = {}
    for d in distributions():
        name = d.metadata["Name"] if d.metadata else None
        if not name:
            continue
        n = norm(name)
        if n in TOOLING or n == own or n.startswith("seismo"):
            continue
        installed[n] = d.version
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        for n in sorted(installed):
            f.write("pypi:%s:whl:%s:compile\n" % (n, installed[n]))
    with open(direct_out, "w", encoding="utf-8", newline="\n") as f:
        for n in sorted(installed):
            if n in direct:
                f.write("pypi:%s:whl:%s:compile\n" % (n, installed[n]))


if __name__ == "__main__":
    main(sys.argv)
