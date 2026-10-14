#!/usr/bin/env bash
# Para en seco las órdenes que no se recuperan.
#
# Se ejecuta ANTES de cada Bash. Lee la orden de la entrada estándar (JSON del evento) y, si encaja
# con algo destructivo, devuelve `deny` con el motivo; en cualquier otro caso calla y deja pasar.
#
# Por qué existe: en este repositorio una base de datos reconstruida cuesta las 178 migraciones de
# Liquibase, y un `git reset --hard` borra trabajo sin commitear que no está en ningún sitio. No es
# desconfianza: es que el coste de equivocarse una vez es mucho mayor que el de escribir esta lista.
#
# No pretende ser una barrera de seguridad —quien quiera saltársela, puede—, sino un seguro contra el
# descuido. Lo que de verdad protege son los permisos de settings.json.
set -uo pipefail

# Necesita `jq`. Si no está instalado, esto DEJA PASAR en vez de bloquearlo todo: un seguro contra
# el descuido que se convierte en un muro al clonar en una máquina sin jq sería peor que no tenerlo.
orden=$(jq -r '.tool_input.command // empty' 2>/dev/null) || exit 0
[ -n "$orden" ] || exit 0

niega() {
  jq -n --arg r "$1" '{hookSpecificOutput: {hookEventName: "PreToolUse",
                       permissionDecision: "deny", permissionDecisionReason: $r}}'
  exit 0
}

case "$orden" in
  *"rm -rf /"*|*"rm -fr /"*)        niega "borrado recursivo desde la raíz" ;;
  *"git reset --hard"*)             niega "git reset --hard tira el trabajo sin commitear, que no está en ningún otro sitio" ;;
  *"git clean -fd"*|*"git clean -fx"*) niega "git clean borra ficheros sin seguimiento sin pasar por la papelera" ;;
  *"git push --force"*|*"git push -f"*) niega "un push forzado reescribe la historia compartida; si de verdad hace falta, lánzalo tú" ;;
  *"DROP DATABASE"*|*"DROP SCHEMA"*) niega "reconstruir esta base cuesta las 178 migraciones de Liquibase" ;;
  *"TRUNCATE "*)                    niega "TRUNCATE no tiene vuelta atrás; si es a propósito, lánzalo tú" ;;
esac
exit 0
