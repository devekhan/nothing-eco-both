@echo off
REM One-time setup: install Git (git-scm.com) and GitHub CLI (cli.github.com),
REM then run "gh auth login" once in a terminal. After that, double-click this file.
cd /d "%~dp0"
git init -b main
git add -A
git commit -m "Nothing Eco phase 1"
gh repo create nothing-eco --private --source=. --push
echo.
echo Done. Open your repo on github.com, then the Actions tab, to watch both builds.
pause
