#!/bin/sh
# Second screen for an AOT build: makes its drawings and texts from your own resources.gpak on the PC and copies them to
# the device (the Lazy JIT build does this by itself). Needs Rust and adb.
#   tools/panel_push.sh <resources.gpak | Mewgenics folder> [adb serial]        APP_ID=<id> for another app id
# adb push cannot create folders in Android/data, so it goes as a .tar that the device's shell unpacks.
set -eu
GAME=$(realpath "$1")
cd "$(dirname "$0")/.."
A="adb${2:+ -s $2}"
D=/sdcard/Android/data/${APP_ID:-io.github.espi0207.mewdroidduo}/files/panel
(cd panelkit && cargo build --release)
rm -rf work/panel && mkdir -p work/panel
panelkit/target/release/panelkit "$GAME" work/panel
cp panel-web/*.html panel-web/*.css panel-web/*.js panel-web/terreno.svg work/panel/
T=$(mktemp -d)
tar -cf "$T/panel.tar" -C work/panel .
$A push "$T/panel.tar" /data/local/tmp/panel.tar >/dev/null
# unpacked aside and swapped in whole: a game that is open keeps its drawings
$A shell "rm -rf $D.new $D.old && mkdir $D.new && cd $D.new && tar -xf /data/local/tmp/panel.tar && rm /data/local/tmp/panel.tar \
  && { [ ! -d $D ] || mv $D $D.old; } && mv $D.new $D && rm -rf $D.old && echo \"panel copied: \$(find $D -type f | wc -l) files\""
rm -rf "$T"
