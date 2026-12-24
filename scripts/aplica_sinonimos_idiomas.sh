#!/usr/bin/env bash
# Añade los analizadores de búsqueda con sinónimos (en, pt, fr, it, de, nl) a un índice que YA existe.
#
# POR QUÉ NO HACE FALTA REINDEXAR. Los sinónimos se aplican al BUSCAR, no al guardar: van en el
# `search_analyzer` del campo. El documento indexado no cambia, cambia cómo se interpreta lo que
# teclea el comprador. Por eso esto es un cambio de ajustes y de mapeo, no una reconstrucción de 80
# minutos.
#
# POR QUÉ NO LO HACE EL BACKEND. Añadir un analizador exige CERRAR el índice, y en producción hay dos
# réplicas que lo intentarían a la vez mientras el escaparate busca. Se hace una vez, a mano y
# mirando. Mientras está cerrado —unos segundos— la búsqueda cae al respaldo por SQL: busca peor, no
# da error. El arranque del backend avisa de los idiomas a los que les falta.
#
# POR QUÉ VA POR EL TÚNEL. OpenSearch no está publicado: vive en Docker en el host del clúster, PRE en
# el puerto 9200 y PRO en el 9210, y solo se llega por `infra/vps/ssh.sh`. El esquema se manda en
# base64 porque el JSON lleva comillas, acentos y chino, y entrecomillarlo a través de ssh es pedir un
# fallo silencioso. Ese guion multiplexa UNA conexión, así que aquí se hace todo en una sola llamada:
# abrir varias dispara el autobaneo de fail2ban.
#
# Uso:  ./aplica_sinonimos_idiomas.sh pre|pro
set -euo pipefail

ENTORNO="${1:?falta el entorno: pre o pro}"
case "$ENTORNO" in
  pre) PUERTO=9200 ;;
  pro) PUERTO=9210 ;;
  *) echo "entorno desconocido: $ENTORNO (pre o pro)"; exit 1 ;;
esac

RAIZ="$(cd "$(dirname "$0")/../.." && pwd)"
SSH="$RAIZ/infra/vps/ssh.sh"
ESQUEMA="$RAIZ/backend/catalog/src/main/resources/opensearch/products-index.json"
INDICE="products-v6"

[ -f "$ESQUEMA" ] || { echo "no encuentro el esquema en $ESQUEMA"; exit 1; }
[ -x "$SSH" ] || { echo "no encuentro $SSH"; exit 1; }

# Los dos cuerpos se arman AQUÍ, desde el esquema que se versiona, para que lo aplicado y lo que
# recibirá un índice nuevo no puedan divergir.
AJUSTES=$(python3 - "$ESQUEMA" <<'PY'
import base64, json, sys
a = json.load(open(sys.argv[1]))["settings"]["analysis"]
idiomas = ["en", "pt", "fr", "it", "de", "nl"]
cuerpo = {"analysis": {
    "filter": {f"nx_syn_{i}": a["filter"][f"nx_syn_{i}"] for i in idiomas},
    "analyzer": {f"nx_{i}_search": a["analyzer"][f"nx_{i}_search"] for i in idiomas}}}
print(base64.b64encode(json.dumps(cuerpo, ensure_ascii=False).encode()).decode())
PY
)
MAPEO=$(python3 - <<'PY'
import base64, json
idiomas = ["en", "pt", "fr", "it", "de", "nl"]
props = {f"title{i.capitalize()}": {"type": "text", "analyzer": f"nx_{i}",
         "search_analyzer": f"nx_{i}_search", "copy_to": "titleAll"} for i in idiomas}
print(base64.b64encode(json.dumps({"properties": props}).encode()).decode())
PY
)

echo "== $INDICE en $ENTORNO (puerto $PUERTO) =="
timeout 600 "$SSH" "
set -e
U=http://172.17.0.1:$PUERTO; I=$INDICE
curl -sf \"\$U/\$I\" >/dev/null || { echo 'el indice no existe'; exit 1; }

# Lo que ya está no se vuelve a poner: cerrar el índice sin necesidad es apagar el buscador por nada.
FALTAN=''
A=\$(curl -s \"\$U/\$I/_settings\")
for i in en pt fr it de nl; do
  case \"\$A\" in *\"nx_\${i}_search\"*) ;; *) FALTAN=\"\$FALTAN \$i\";; esac
done
[ -n \"\$FALTAN\" ] || { echo 'ya los tiene todos — nada que hacer'; exit 0; }
echo \"faltan:\$FALTAN\"

echo '$AJUSTES' | base64 -d > /tmp/nx-syn-ajustes.json
echo '$MAPEO'   | base64 -d > /tmp/nx-syn-mapeo.json
# Si algo falla a media faena el índice NO se queda cerrado: se reabre pase lo que pase.
trap 'curl -s -XPOST \"\$U/\$I/_open\" >/dev/null; rm -f /tmp/nx-syn-*.json' EXIT

echo '-- cerrando'; curl -sf -XPOST \"\$U/\$I/_close\" >/dev/null
echo '-- anadiendo los analizadores'
curl -sf -XPUT \"\$U/\$I/_settings\" -H 'Content-Type: application/json' --data-binary @/tmp/nx-syn-ajustes.json >/dev/null
echo '-- reabriendo'; curl -sf -XPOST \"\$U/\$I/_open\" >/dev/null
curl -sf \"\$U/_cluster/health/\$I?wait_for_status=yellow&timeout=60s\" >/dev/null

# El search_analyzer SI se cambia con el indice abierto; el analyzer de indexar no, y no se toca.
echo '-- apuntando los titulos a su analizador de busqueda'
curl -sf -XPUT \"\$U/\$I/_mapping\" -H 'Content-Type: application/json' --data-binary @/tmp/nx-syn-mapeo.json >/dev/null

echo '== comprobacion: el analizador expande de verdad =='
for caso in en:spectacles pt:carteira fr:chandail it:soprabito de:uberzieher nl:gympen; do
  L=\${caso%%:*}; T=\${caso#*:}
  curl -s -XPOST \"\$U/\$I/_analyze\" -H 'Content-Type: application/json' \
    -d \"{\\\"analyzer\\\":\\\"nx_\${L}_search\\\",\\\"text\\\":\\\"\$T\\\"}\" \
    | python3 -c \"import json,sys; t=json.load(sys.stdin)['tokens']; print('  \$L «\$T» ->', ','.join(x['token'] for x in t))\"
done
echo 'hecho — los sinonimos actuan ya, sin reindexar'
"
