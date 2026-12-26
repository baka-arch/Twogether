#!/usr/bin/env bash
# Installs the Twogether laptop widget for your user (Arch, CachyOS and similar).
#
#   laptop/install.sh                     uses ../app/google-services.json
#   laptop/install.sh YOUR-PROJECT-ID     if that file isn't on this laptop
#   laptop/install.sh --uninstall
set -euo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
config=${XDG_CONFIG_HOME:-$HOME/.config}
program=$HOME/.local/bin/twogether-widget
launcher=$config/autostart/twogether-widget.desktop
python=/usr/bin/python3 # not a conda or pyenv one: those lack the system libraries

if [[ ${1:-} == --uninstall ]]; then
    rm -f "$program" "$launcher" "$config"/twogether-widget/{config,link}.json
    echo "Removed. If the widget is still on screen: pkill -f $program"
    echo "Also unlink the laptop in the phone app: ⋮ → Laptop widget."
    exit
fi

if ! "$python" - 2>/dev/null <<'PY'; then
import cairo, cryptography, gi, qrcode
gi.require_version("Gtk", "3.0")
gi.require_version("GtkLayerShell", "0.1")
from gi.repository import Gtk, GtkLayerShell
PY
    echo "Some packages are missing. Install them, then run this again:"
    echo "  sudo pacman -S --needed gtk3 gtk-layer-shell python-gobject python-cairo python-cryptography python-qrcode"
    exit 1
fi

project=${1:-}
if [[ -z $project ]]; then
    services=$here/../app/google-services.json
    if [[ ! -f $services ]]; then
        echo "Give your Firebase project ID (Firebase console → Settings → General):"
        echo "  $0 YOUR-PROJECT-ID"
        exit 1
    fi
    project=$("$python" -c 'import json, sys; print(json.load(open(sys.argv[1]))["project_info"]["project_id"])' "$services")
fi

"$python" - "$config/twogether-widget" "$project" <<'PY'
import json, pathlib, sys
folder = pathlib.Path(sys.argv[1])
folder.mkdir(parents=True, exist_ok=True)
file = folder / "config.json"
settings = {"corner": "top-right", "margin": 40, "width": 260, "height": 340}
if file.exists():
    settings.update(json.loads(file.read_text()))
settings["project"] = sys.argv[2]
file.write_text(json.dumps(settings, indent=2) + "\n")
PY

install -Dm755 "$here/twogether_widget.py" "$program"
sed -i "1s|.*|#!$python|" "$program"
mkdir -p "$(dirname "$launcher")"
cat > "$launcher" <<DESKTOP
[Desktop Entry]
Type=Application
Name=Twogether widget
Exec=$program
DESKTOP

echo "Installed for Firebase project \"$project\"."
echo "Start it now:  setsid -f $program"
echo "KDE Plasma starts it when you log in. On Hyprland, add this to your config:"
echo "  exec-once = $program"
