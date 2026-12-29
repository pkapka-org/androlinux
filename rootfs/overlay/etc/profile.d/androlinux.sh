# AndroLinux shell defaults
export LANG="${LANG:-C.UTF-8}"
export HOODFIT_VAULT_SOCKET="${HOODFIT_VAULT_SOCKET:-/run/androlinux/vault.sock}"
case ":$PATH:" in *:/usr/local/bin:*) ;; *) PATH="/usr/local/bin:$PATH" ;; esac
export PATH
if [ -n "${PS1:-}" ]; then
  PS1='\[\e[1;32m\]androlinux\[\e[0m\]:\[\e[1;34m\]\w\[\e[0m\]\$ '
fi
# When the desktop is running, programs started from a terminal open their windows there.
if [ -s /run/androlinux/display ]; then
  DISPLAY=$(cat /run/androlinux/display); XAUTHORITY="$HOME/.Xauthority"
  export DISPLAY XAUTHORITY
  [ -S /tmp/runtime-root/bus ] && export DBUS_SESSION_BUS_ADDRESS=unix:path=/tmp/runtime-root/bus
fi
