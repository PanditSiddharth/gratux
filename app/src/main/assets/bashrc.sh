# ~/.bashrc - created once by Gratux, edit it freely.

# Short prompt, like Termux. Examples:
#   PS1='\w \$ '                 -> current folder + $
#   PS1='\[\e[32m\]\u\[\e[0m\] \$ '  -> green user name
PS1='\$ '

alias ls='ls --color=auto'
alias ll='ls -lah'
alias grep='grep --color=auto'

# Rewrites "#!/usr/bin/env node" in ./node_modules/.bin (needed only if you run
# a project binary directly; npm, npx and "npm run" do this automatically).
alias fixbins='"$PREFIX/libexec/gratux/npm-shell" -c :'

# Only Gratux's own environment is loaded. The scripts Termux ships in
# $PREFIX/etc/profile.d expect the Termux app (first-run "second stage" setup etc.)
# and print errors here, so they are intentionally not sourced.
[ -r "$PREFIX/etc/profile.d/00-gratux.sh" ] && . "$PREFIX/etc/profile.d/00-gratux.sh"
