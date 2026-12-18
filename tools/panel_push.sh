#!/bin/sh
# Copia work/panel (de tools/panel_bundle.py) a la consola: files/panel/ de la app.
# adb push no puede crear carpetas ni cambiar dueños en Android/data, así que va como un .tar
# que la shell del dispositivo descomprime allí.  uso: tools/panel_push.sh [serie adb]
set -eu
cd "$(dirname "$0")/.."
A="adb${1:+ -s $1}"
D=/sdcard/Android/data/ch.plum.mewgenics/files/panel
T=$(mktemp -d)
tar -cf "$T/panel.tar" -C work/panel .
$A push "$T/panel.tar" /data/local/tmp/panel.tar >/dev/null
# se descomprime aparte y se cambia de golpe: si el juego está abierto, no se queda sin dibujos a medias
$A shell "rm -rf $D.nuevo $D.viejo && mkdir $D.nuevo && cd $D.nuevo && tar -xf /data/local/tmp/panel.tar && rm /data/local/tmp/panel.tar \
  && { [ ! -d $D ] || mv $D $D.viejo; } && mv $D.nuevo $D && rm -rf $D.viejo && echo \"panel copiado: \$(find $D -type f | wc -l) archivos\""
rm -rf "$T"
