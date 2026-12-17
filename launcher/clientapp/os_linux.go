//go:build linux

package main

import (
	"os/exec"
	"time"
)

func runUI(home string) {
	opened := false
	for _, c := range [][]string{{"xdg-open", home}, {"gio", "open", home}, {"sensible-browser", home}, {"x-www-browser", home}} {
		if _, err := exec.LookPath(c[0]); err == nil {
			_ = exec.Command(c[0], c[1:]...).Start()
			opened = true
			break
		}
	}
	if !opened {
		println("Открой в браузере:", home)
	}
	// держим процесс (локальный сервер) живым
	for {
		time.Sleep(time.Hour)
	}
}
