#!/usr/bin/env python3
"""Compila y prueba solo los módulos a los que alcanza lo que has cambiado respecto a origin/develop.

  scripts/modules.py            pasa las unitarias de esos módulos
  scripts/modules.py --ver      solo enseña qué módulos tocan y por qué
  scripts/modules.py --it       además, las de integración etiquetadas con esos módulos (necesita Docker)
  scripts/modules.py --todo     todos los módulos; con --it, la batería completa
  scripts/modules.py --base X   compara con X en vez de con origin/develop
  scripts/modules.py --modulos a,b   esos módulos, haya cambios o no
  scripts/modules.py --grupos N  reparte TODOS los módulos en N grupos parejos y los escribe en JSON (lo usa el CI)

Un cambio de conducta que no toque una clase usada desde otro módulo no lo ve: por eso el CI pasa siempre todas.
"""
import argparse
import json
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MODULES = [m for m in re.findall(r"<module>([\w-]+)</module>", (ROOT / "pom.xml").read_text()) if m != "test-support"]
NAME = re.compile(r"com\.nx036\.dropshipping(?:\.\w+)+")
PARENTS = re.compile(r"\b(?:extends|implements|permits)\s+([\w\s.,<>?&@]+?)\s*(?=\{|\bimplements\b|\bpermits\b)")
COMMENT = re.compile(r"/\*.*?\*/|(?m:(?:^|(?<=\s))//.*$)", re.S)
EVERYTHING = re.compile(r"^(pom\.xml|test-support/.*|app/src/main/resources/(application.*|db/.*))$")
NOTHING = re.compile(r"(^(docs|scripts|loadtests|certificacion|tools|\.github|\.claude)/|\.md$|^[^/]+$)")


def git(*args):
    return subprocess.run(["git", "-C", str(ROOT), *args], capture_output=True, text=True, check=True).stdout


def changed_files(base):
    start = git("merge-base", base, "HEAD").strip()
    tracked = git("diff", "--name-only", "--no-renames", start).splitlines()
    return sorted(set(tracked + git("ls-files", "--others", "--exclude-standard").splitlines()))


def class_name(path):
    match = re.match(r"[\w-]+/src/(?:main|test)/java/(.+)\.java$", path)
    return match and match.group(1).replace("/", ".")


def index():
    """Por cada fichero Java: su módulo, los nombres completos que menciona y los nombres simples de sus padres."""
    files = []
    for module in MODULES:
        for file in (ROOT / module / "src").rglob("*.java"):
            text = COMMENT.sub("", file.read_text(encoding="utf-8"))  # nombrarla en un comentario no es usarla
            parents = {w for group in PARENTS.findall(text) for w in re.findall(r"\w+", group)}
            files.append((module, class_name(str(file.relative_to(ROOT))), set(NAME.findall(text)), parents))
    return files


def users(changed_class, files):
    """Módulos que usan la clase. Quien hereda de ella cuenta como cambiado: sus usuarios la usan sin nombrarla."""
    pending, seen, found = [changed_class], set(), {}
    while pending:
        current = pending.pop()
        if current in seen:
            continue
        seen.add(current)
        package, simple = current.rsplit(".", 1)
        for module, name, mentions, parents in files:
            named = any(m == current or m.startswith(current + ".") for m in mentions)
            if named:
                found.setdefault(module, current)
            if simple in parents and (named or name.rsplit(".", 1)[0] == package):
                pending.append(name)
    return found


def affected(paths):
    reasons = {}
    files = None
    for path in paths:
        if EVERYTHING.match(path):
            return {m: path for m in MODULES}
        module = path.split("/", 1)[0]
        if NOTHING.search(path) or module not in MODULES:
            continue
        reasons.setdefault(module, path)
        if path == f"{module}/pom.xml":
            for later in MODULES[MODULES.index(module):]:
                reasons.setdefault(later, path)
        elif path.startswith(f"{module}/src/main/java/") and class_name(path):
            files = files or index()
            for user, through in users(class_name(path), files).items():
                reasons.setdefault(user, f"usa {through.rsplit('.', 1)[1]} ({module})")
    return reasons


def maven(goal, selected, last, *extra):
    skipped = [f"-Dskip.{m}=true" for m in MODULES if m not in selected]
    command = ["mvn", "-B", goal, "-pl", last, "-am", *skipped, *extra]
    print("+", " ".join(command), flush=True)
    return subprocess.run(command, cwd=ROOT).returncode


def groups(count):
    """Tramos seguidos de módulos con un número de pruebas parecido. Entre todos los suman todos: nadie los lista a mano."""
    sizes = [sum("@Test" in f.read_text(encoding="utf-8") for f in (ROOT / m / "src/test").rglob("*Test.java")) + 1
             for m in MODULES]
    result, done = [[] for _ in range(count)], 0
    for module, size in zip(MODULES, sizes):
        result[min(count - 1, int((done + size / 2) * count / sum(sizes)))].append(module)
        done += size
    return [",".join(g) for g in result if g]


def main():
    options = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    options.add_argument("--ver", action="store_true")
    options.add_argument("--it", action="store_true")
    options.add_argument("--todo", action="store_true")
    options.add_argument("--modulos")
    options.add_argument("--grupos", type=int)
    options.add_argument("--base", default="origin/develop")
    args = options.parse_args()

    if args.grupos:
        print(json.dumps(groups(args.grupos)))
        return 0
    if args.modulos:
        asked = args.modulos.split(",")
        unknown = [m for m in asked if m not in MODULES]
        if unknown:
            options.error(f"no existe el módulo {', '.join(unknown)}")
        reasons = {m: "--modulos" for m in asked}
    else:
        reasons = {m: "--todo" for m in MODULES} if args.todo else affected(changed_files(args.base))
    selected = [m for m in MODULES if m in reasons]
    if not selected:
        print("Nada que probar: no ha cambiado ningún módulo.")
        return 0
    for module in selected:
        print(f"  {module:<12} {reasons[module]}")
    if args.ver:
        return 0
    if args.todo:
        return maven("verify" if args.it else "test", MODULES, "app")
    failed = maven("test", selected, selected[-1])
    if failed or not args.it:
        return failed
    # -Dgroups filtra también las unitarias de app: ninguna lleva etiqueta, así que aquí no se repiten.
    return maven("verify", ["app"], "app", "-Dgroups=" + "|".join(selected))


if __name__ == "__main__":
    sys.exit(main())
