@echo off

wt.exe -w new -M ^
  new-tab -p "Rabbit Local" --title "Rabbit / Local" --suppressApplicationTitle ^
  ; split-pane -V -s 0.60 -p "Rabbit Logs" --title "Rabbit / Logs" --suppressApplicationTitle ^
  ; move-focus first ^
  ; split-pane -H -s 0.50 -p "Rabbit SSH" --title "Rabbit / Server" --suppressApplicationTitle ^
  ; move-focus first