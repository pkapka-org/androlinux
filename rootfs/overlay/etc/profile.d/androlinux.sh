# AndroLinux shell defaults
export LANG="${LANG:-C.UTF-8}"
export HOODFIT_VAULT_SOCKET="${HOODFIT_VAULT_SOCKET:-/run/androlinux/vault.sock}"
case ":$PATH:" in *:/usr/local/bin:*) ;; *) PATH="/usr/local/bin:$PATH" ;; esac
export PATH
if [ -n "${PS1:-}" ]; then
  PS1='\[\e[1;32m\]androlinux\[\e[0m\]:\[\e[1;34m\]\w\[\e[0m\]\$ '
fi
