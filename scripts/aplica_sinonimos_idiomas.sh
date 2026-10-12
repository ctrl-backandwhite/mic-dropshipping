#!/usr/bin/env bash
# Añade los analizadores de búsqueda con sinónimos (en, pt, fr, it, de, nl) a un índice que YA existe.
#
# POR QUÉ NO HACE FALTA REINDEXAR. Los sinónimos se aplican al BUSCAR, no al guardar: el documento
# indexado no cambia, cambia cómo se interpreta lo que teclea el comprador. Por eso esto es un cambio
# de ajustes y de `search_analyzer`, no una reconstrucción de 80 minutos.
#
# POR QUÉ NO LO HACE EL BACKEND. Añadir un analizador exige CERRAR el índice, y en producción hay
# varias réplicas que lo intentarían a la vez mientras el escaparate busca. Se hace una vez, a mano y
# mirando. Mientras está cerrado —unos segundos— la búsqueda cae al respaldo por SQL; no da error al
# comprador, solo busca peor.
#
# Uso:  ./aplica_sinonimos_idiomas.sh <url-de-opensearch> [indice]
#       ./aplica_sinonimos_idiomas.sh http://172.17.0.1:9200          # PRE
#       ./aplica_sinonimos_idiomas.sh http://172.17.0.1:9210          # PRO
set -euo pipefail

URL="${1:?falta la url de opensearch}"
INDICE="${2:-products-v6}"
ESQUEMA="$(cd "$(dirname "$0")/.." && pwd)/src/main/resources/opensearch/products-index.json"
IDIOMAS=(en pt fr it de nl)

[ -f "$ESQUEMA" ] || { echo "no encuentro el esquema en $ESQUEMA"; exit 1; }

echo "== $INDICE en $URL =="
if ! curl -sf "$URL/$INDICE" >/dev/null; then echo "el índice no existe"; exit 1; fi

# Lo que ya está no se vuelve a poner: cerrar el índice sin necesidad es apagar el buscador por nada.
PENDIENTES=()
AJUSTES=$(curl -s "$URL/$INDICE/_settings")
for i in "${IDIOMAS[@]}"; do
  case "$AJUSTES" in *"nx_${i}_search"*) ;; *) PENDIENTES+=("$i");; esac
done
if [ ${#PENDIENTES[@]} -eq 0 ]; then echo "ya los tiene todos — nada que hacer"; exit 0; fi
echo "faltan: ${PENDIENTES[*]}"

CUERPO=$(python3 - "$ESQUEMA" "${PENDIENTES[@]}" <<'PY'
import json, sys
esquema = json.load(open(sys.argv[1]))
a = esquema["settings"]["analysis"]
filtros, analizadores = {}, {}
for i in sys.argv[2:]:
    filtros[f"nx_syn_{i}"] = a["filter"][f"nx_syn_{i}"]
    analizadores[f"nx_{i}_search"] = a["analyzer"][f"nx_{i}_search"]
print(json.dumps({"analysis": {"filter": filtros, "analyzer": analizadores}}, ensure_ascii=False))
PY
)

echo "-- cerrando"; curl -sf -XPOST "$URL/$INDICE/_close" >/dev/null
# Si la actualización falla, el índice NO se queda cerrado: reabrir pase lo que pase.
trap 'echo "-- reabriendo"; curl -s -XPOST "$URL/$INDICE/_open" >/dev/null' EXIT
echo "-- añadiendo los analizadores"
curl -sf -XPUT "$URL/$INDICE/_settings" -H 'Content-Type: application/json' -d "$CUERPO" >/dev/null
trap - EXIT
echo "-- reabriendo"; curl -sf -XPOST "$URL/$INDICE/_open" >/dev/null
curl -sf "$URL/_cluster/health/$INDICE?wait_for_status=yellow&timeout=60s" >/dev/null

# `search_analyzer` SÍ se puede cambiar con el índice abierto (el de indexar no, y por eso no se toca).
echo "-- apuntando los títulos a su analizador de búsqueda"
MAPEO=$(python3 - "${PENDIENTES[@]}" <<'PY'
import json, sys
props = {f"title{i.capitalize()}": {"type": "text", "analyzer": f"nx_{i}",
         "search_analyzer": f"nx_{i}_search", "copy_to": "titleAll"} for i in sys.argv[1:]}
print(json.dumps({"properties": props}))
PY
)
curl -sf -XPUT "$URL/$INDICE/_mapping" -H 'Content-Type: application/json' -d "$MAPEO" >/dev/null

echo "== comprobación =="
for i in "${PENDIENTES[@]}"; do
  tiene=$(curl -s "$URL/$INDICE/_settings" | grep -c "nx_${i}_search" || true)
  campo=$(curl -s "$URL/$INDICE/_mapping/field/title${i^}" | grep -c "nx_${i}_search" || true)
  echo "  $i: analizador=$tiene campo=$campo"
done
echo "hecho — los sinónimos actúan ya, sin reindexar"
