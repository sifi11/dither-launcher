#!/bin/bash
# Succeeds while display :1 can answer: it runs, and the launcher hasn't paused it.
read -r pid 2>/dev/null </tmp/.X1-lock || exit 1
# Under proot a program also looks stopped for a moment at each system call, so one look isn't enough.
for _ in 1 2 3 4; do
    state=
    while read -r key value _; do
        case $key in
            Name:) [[ $value == Xvnc ]] || exit 1 ;;
            State:) state=$value; break ;;
        esac
    done 2>/dev/null <"/proc/$pid/status"
    case $state in
        ''|Z|X) exit 1 ;;
        t|T) sleep 0.05 ;;
        *) exit 0 ;;
    esac
done
exit 1
