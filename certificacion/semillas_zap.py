"""Gancho de ZAP: visita cada ruta de la API antes del análisis.

La API no enlaza nada, así que el rastreador solo encontraba las páginas públicas y las semillas de
`urls-api.txt` se generaban sin que nadie las leyera.
"""


def zap_started(zap, target):
    with open("/zap/wrk/urls-api.txt", encoding="utf-8") as f:
        for url in f.read().split():
            # `logout` cerraría la sesión con la que se está escaneando.
            if "logout" not in url:
                zap.core.access_url(url=url, followredirects=False)
