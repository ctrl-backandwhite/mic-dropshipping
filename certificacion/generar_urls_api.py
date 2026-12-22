#!/usr/bin/env python3
"""Genera las URLs semilla que ZAP debe atacar, leyéndolas del propio código.

Por qué no se usa la especificación OpenAPI: `/v3/api-docs` está detrás del servidor de autorización y
responde 302 hacia /login, así que ZAP no puede descargarla. Y sin semillas, su rastreador solo encuentra
las tres páginas públicas: el escaneo pasa en verde sin haber tocado la API.

Aquí se recorren las interfaces `*Api` y los controladores, se combinan el @RequestMapping de la clase con
el mapping de cada método, y se sustituyen los {id} por identificadores reales de los actores para que las
peticiones lleguen a la lógica en vez de morir en un 400 de conversión.
"""
import json
import os
import re
import sys

RAIZ = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "src", "main", "java")
SALIDA = os.path.join(os.path.dirname(os.path.abspath(__file__)), "zap", "urls-api.txt")

CLASE = re.compile(r'@RequestMapping\((?:value\s*=\s*)?"([^"]+)"')
METODO = re.compile(r'@(Get|Post|Put|Patch|Delete)Mapping\b(?:\((?:(?:value|path)\s*=\s*)?"([^"]*)")?')


def metodos_y_rutas():
    """Pares (método, ruta) de toda la API.

    El prefijo suele estar en el controlador y los métodos en la interfaz `*Api` que implementa. Mirando cada
    fichero por separado se perdían dos de cada tres rutas, y con ellas el checkout, la cartera y el acceso.
    """
    clases = {}
    for base, _, ficheros in os.walk(RAIZ):
        for f in ficheros:
            if f.endswith(".java"):
                with open(os.path.join(base, f), encoding="utf-8", errors="replace") as fuente:
                    clases[f[:-5]] = fuente.read()
    encontradas = set()
    for nombre, texto in clases.items():
        metodos = METODO.findall(texto)
        if not metodos:
            continue
        propio = CLASE.search(texto)
        prefijos = [propio.group(1)] if propio else [
            m.group(1) for otro in clases.values()
            if re.search(r"implements[^{]*\b" + nombre + r"\b", otro) and (m := CLASE.search(otro))]
        for prefijo in prefijos or [""]:
            for metodo, sufijo in metodos:
                ruta = sufijo if sufijo.startswith("/api") else (prefijo.rstrip("/") + "/" + sufijo.lstrip("/"))
                if ruta.startswith("/api"):
                    encontradas.add((metodo.upper(), ruta.rstrip("/")))
    return encontradas


def rutas():
    """Las que ZAP visita: solo lecturas."""
    return {ruta for metodo, ruta in metodos_y_rutas() if metodo == "GET"}


def concretar(rutas_crudas):
    """Cambia los {parametros} por valores reales: una ruta con {id} sin resolver no prueba nada."""
    valores = {}
    try:
        actores = json.load(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "actores.json")))
        recursos = actores.get("recursos", {})
        producto = actores.get("producto") or {}
        valores = {
            "id": recursos.get("pedido") or producto.get("id") or "",
            "productId": producto.get("id") or "",
            "orderId": recursos.get("pedido") or "",
            "slug": producto.get("slug") or "",
        }
    except Exception:  # noqa: BLE001
        pass
    generico = valores.get("id") or "00000000-0000-0000-0000-000000000000"

    salida = set()
    for r in rutas_crudas:
        concreta = r
        for parametro in re.findall(r"\{(\w+)\}", r):
            concreta = concreta.replace("{" + parametro + "}", valores.get(parametro) or generico)
        if "{" in concreta:
            continue
        salida.add(concreta)
    return sorted(salida)


if __name__ == "__main__":
    base = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:18082"
    finales = concretar(rutas())
    if not finales:
        # Con la ruta mal puesta salían 0 y ZAP pasaba en verde sin haber tocado la API.
        sys.exit(f"ninguna ruta encontrada en {RAIZ}")
    os.makedirs(os.path.dirname(SALIDA), exist_ok=True)
    with open(SALIDA, "w") as f:
        for r in finales:
            f.write(base + r + "\n")
    print(f"{len(finales)} URLs escritas en {SALIDA}")
