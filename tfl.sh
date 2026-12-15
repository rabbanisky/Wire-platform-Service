export PATH="$PATH:/c/Program Files/GitHub CLI"
cd C:/Users/mailt/AppData/Local/Temp/claude/s/233897730101/scratchpad/wps-1797301317
RID=$(gh run list --branch feature/gcp-hierarchy --limit 1 --json databaseId -q '.[0].databaseId')
JID=$(gh run view $RID --json jobs -q '.jobs[]|select(.name=="terraform-check")|.databaseId')
gh api --allow-escape-sequences repos/rabbanisky/Wire-platform-Service/actions/jobs/$JID/logs 2>&1 | sed 's/\x1b\[[0-9;]*m//g' | sed 's/^[0-9TZ:.-]* //' | grep -v '^##\[\|^\[command\]' | grep -n -i -B2 -A14 'error\|fail\|Success!\|terraform fmt\|diff' | head -${1:-80}
