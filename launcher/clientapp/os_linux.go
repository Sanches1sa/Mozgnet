//go:build linux

package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"time"
)

// runUI на Linux открывает ОТДЕЛЬНОЕ ОКНО-ПРИЛОЖЕНИЕ (как на Windows):
// у современных браузеров есть режим «--app» (без адресной строки и вкладок),
// окно с собственным классом/иконкой в панели задач. Если ни один браузер не
// поддерживает app-режим, открываем обычной вкладкой; сервер держим живым.
func runUI(home string) {
	ensureDesktopEntry()
	// 1) окно приложения (app-режим браузера). Если окно живёт дольше пары
	// секунд — ждём его закрытия и на этом завершаемся (как закрытие окна на
	// Windows). Если браузер вышел мгновенно (нет дисплея, --app не поддержан)
	// — считаем это неудачей и переходим к запасному варианту.
	if cmd := appWindow(home, "StarGate"); cmd != nil {
		if err := cmd.Start(); err == nil {
			t0 := time.Now()
			_ = cmd.Wait()
			if time.Since(t0) > 3*time.Second {
				return
			}
		}
	}
	// 2) запасной вариант — обычная вкладка браузера
	for _, c := range [][]string{{"xdg-open", home}, {"gio", "open", home}, {"sensible-browser", home}, {"x-www-browser", home}} {
		if _, err := exec.LookPath(c[0]); err == nil {
			_ = exec.Command(c[0], c[1:]...).Start()
			break
		}
	}
	println("Star Gate открыт в браузере:", home)
	for {
		time.Sleep(time.Hour)
	}
}

// openTool открывает экран облака (App Lab / рабочий стол / панель) ОТДЕЛЬНЫМ
// окном, чтобы окно чата оставалось на месте. true — окно открыто.
func openTool(url string) bool {
	if cmd := appWindow(url, "StarGateTool"); cmd != nil {
		if err := cmd.Start(); err == nil {
			return true
		}
	}
	for _, c := range [][]string{{"xdg-open", url}, {"gio", "open", url}} {
		if _, err := exec.LookPath(c[0]); err == nil {
			if exec.Command(c[0], c[1:]...).Start() == nil {
				return true
			}
		}
	}
	return false
}

// appWindow подбирает установленный браузер и возвращает команду запуска окна
// приложения (без адресной строки и вкладок). nil — подходящего нет.
func appWindow(url, class string) *exec.Cmd {
	prof := filepath.Join(userDir(), "browser")
	_ = os.MkdirAll(prof, 0o755)
	for _, bin := range []string{
		"chromium", "chromium-browser", "google-chrome", "google-chrome-stable",
		"brave-browser", "microsoft-edge", "vivaldi",
	} {
		if p, err := exec.LookPath(bin); err == nil {
			return exec.Command(p,
				"--app="+url,
				"--class="+class,
				"--user-data-dir="+prof,
				"--no-first-run",
				"--no-default-browser-check",
				"--window-size=1200,820")
		}
	}
	if p, err := exec.LookPath("epiphany"); err == nil {
		return exec.Command(p, "-a", "--profile="+prof, url)
	}
	return nil
}

func userDir() string {
	base, err := os.UserConfigDir()
	if err != nil || base == "" {
		base = filepath.Join(os.Getenv("HOME"), ".config")
	}
	d := filepath.Join(base, "neuro12-app")
	_ = os.MkdirAll(d, 0o755)
	return d
}

// ensureDesktopEntry делает ярлык приложения (меню + своя иконка), чтобы
// Star Gate выглядел как настоящее приложение, а не как окно браузера.
func ensureDesktopEntry() {
	exe, err := os.Executable()
	if err != nil {
		return
	}
	exe, _ = filepath.Abs(exe)
	appsDir := filepath.Join(xdgDataHome(), "applications")
	if err := os.MkdirAll(appsDir, 0o755); err != nil {
		return
	}
	iconPath := filepath.Join(userDir(), "stargate.svg")
	if _, err := os.Stat(iconPath); err != nil {
		_ = os.WriteFile(iconPath, []byte(iconSVG), 0o644)
	}
	entry := "[Desktop Entry]\n" +
		"Type=Application\n" +
		"Name=Star Gate\n" +
		"Comment=Клиент облака Star Gate (чат, App Lab, рабочий стол)\n" +
		"Exec=" + exe + "\n" +
		"Icon=" + iconPath + "\n" +
		"Terminal=false\n" +
		"Categories=Network;Utility;\n" +
		"StartupWMClass=StarGate\n"
	_ = os.WriteFile(filepath.Join(appsDir, "stargate-neuro12.desktop"), []byte(entry), 0o644)
}

func xdgDataHome() string {
	if d := os.Getenv("XDG_DATA_HOME"); d != "" {
		return d
	}
	return filepath.Join(os.Getenv("HOME"), ".local", "share")
}

const iconSVG = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#34e3b0"/><stop offset="1" stop-color="#1f9e86"/></linearGradient></defs><rect width="64" height="64" rx="14" fill="#0b1620"/><circle cx="32" cy="32" r="16" fill="none" stroke="url(#g)" stroke-width="5"/><circle cx="32" cy="32" r="5" fill="url(#g)"/></svg>`
