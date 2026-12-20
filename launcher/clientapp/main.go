// Star Gate — КЛИЕНТ для компьютера (как приложение Claude).
// Отдельное окно-чат: слева беседы, справа чат, сверху выбор модели.
// Говорит с облаком на сервере по API (/api/v1/ask), ключ n12-… из панели.
// Windows: окно WebView2 (один .exe). Linux: открывает в браузере.
package main

import (
	"bytes"
	"crypto/tls"
	"embed"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"
)

//go:embed ui/index.html
var uiFS embed.FS

type Cfg struct {
	Addr string `json:"addr"`
	Key  string `json:"key"`
}

var cfg Cfg

func cfgPath() string {
	d, err := os.UserConfigDir()
	if err != nil || d == "" {
		d, _ = os.UserHomeDir()
	}
	return filepath.Join(d, "neuro12-app", "config.json")
}

func loadCfg() {
	if b, err := os.ReadFile(cfgPath()); err == nil {
		json.Unmarshal(b, &cfg)
	}
}

func saveCfg() {
	p := cfgPath()
	os.MkdirAll(filepath.Dir(p), 0700)
	if b, err := json.MarshalIndent(cfg, "", "  "); err == nil {
		os.WriteFile(p, b, 0600)
	}
}

// normAddr: "10.0.0.5" -> "http://10.0.0.5:8077", сохраняет заданные схему/порт.
func normAddr(a string) string {
	a = strings.TrimSpace(a)
	if a == "" {
		return ""
	}
	if !strings.HasPrefix(a, "http://") && !strings.HasPrefix(a, "https://") {
		a = "http://" + a
	}
	a = strings.TrimRight(a, "/")
	tail := a[strings.Index(a, "://")+3:]
	if !strings.Contains(tail, ":") && strings.HasPrefix(a, "http://") {
		a += ":8077"
	}
	return a
}

var httpc = &http.Client{
	Timeout: 150 * time.Second,
	Transport: &http.Transport{
		Proxy:           nil,
		TLSClientConfig: &tls.Config{InsecureSkipVerify: true},
		DialContext:     (&net.Dialer{Timeout: 8 * time.Second}).DialContext,
	},
}

// forward: POST addr+path с телом и ключом; вернуть тело ответа и код.
func forward(method, addr, path, key string, body []byte) (int, []byte, error) {
	req, err := http.NewRequest(method, addr+path, bytes.NewReader(body))
	if err != nil {
		return 0, nil, err
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	if key != "" {
		req.Header.Set("Authorization", "Bearer "+key)
	}
	req.Header.Set("User-Agent", "neuro12-app")
	resp, err := httpc.Do(req)
	if err != nil {
		return 0, nil, err
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(io.LimitReader(resp.Body, 8<<20))
	return resp.StatusCode, b, nil
}

func writeJSON(w http.ResponseWriter, code int, v interface{}) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(code)
	json.NewEncoder(w).Encode(v)
}

func readBody(r *http.Request) map[string]interface{} {
	m := map[string]interface{}{}
	b, _ := io.ReadAll(io.LimitReader(r.Body, 1<<20))
	json.Unmarshal(b, &m)
	return m
}

func handler() http.Handler {
	mux := http.NewServeMux()

	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/" {
			http.NotFound(w, r)
			return
		}
		b, _ := uiFS.ReadFile("ui/index.html")
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Write(b)
	})

	// проверка адреса+ключа и сохранение настроек
	mux.HandleFunc("/health", func(w http.ResponseWriter, r *http.Request) {
		m := readBody(r)
		addr := normAddr(fmt.Sprint(m["addr"]))
		key := strings.TrimSpace(fmt.Sprint(m["key"]))
		if m["key"] == nil {
			key = ""
		}
		if addr == "" {
			writeJSON(w, 200, map[string]interface{}{"ok": false, "error": "нет адреса"})
			return
		}
		code, b, err := forward("GET", addr, "/api/v1/info", key, nil)
		if err != nil {
			writeJSON(w, 200, map[string]interface{}{"ok": false, "error": errText(err)})
			return
		}
		if code == 401 || code == 403 {
			writeJSON(w, 200, map[string]interface{}{"ok": false, "error": "ключ не принят (создай ключ в панели облака → ключи для приложений)"})
			return
		}
		if code >= 400 {
			// /api/v1/info может быть недоступен — пробуем /api/health (без ключа)
			if c2, _, e2 := forward("GET", addr, "/api/health", "", nil); e2 == nil && c2 < 400 {
				cfg = Cfg{Addr: addr, Key: key}
				saveCfg()
				writeJSON(w, 200, map[string]interface{}{"ok": true})
				return
			}
			writeJSON(w, 200, map[string]interface{}{"ok": false, "error": fmt.Sprintf("облако ответило кодом %d", code)})
			return
		}
		ver := ""
		var info map[string]interface{}
		if json.Unmarshal(b, &info) == nil {
			ver = fmt.Sprint(info["version"])
		}
		cfg = Cfg{Addr: addr, Key: key}
		saveCfg()
		writeJSON(w, 200, map[string]interface{}{"ok": true, "version": ver})
	})

	mux.HandleFunc("/cfg", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, 200, map[string]interface{}{"addr": cfg.Addr, "hasKey": cfg.Key != ""})
	})

	// чат: клиент шлёт {question,mode,session,name}; добавляем ключ и адрес
	mux.HandleFunc("/ask", func(w http.ResponseWriter, r *http.Request) {
		if cfg.Addr == "" {
			writeJSON(w, 200, map[string]interface{}{"ok": false, "error": "не подключено к облаку"})
			return
		}
		b, _ := io.ReadAll(io.LimitReader(r.Body, 1<<20))
		code, out, err := forward("POST", cfg.Addr, "/api/v1/ask", cfg.Key, b)
		if err != nil {
			writeJSON(w, 200, map[string]interface{}{"ok": false, "error": errText(err)})
			return
		}
		passThrough(w, code, out)
	})

	// /tool?view=applab|desktop|"" — открыть экран облака.
	// Linux: отдельным окном (чат остаётся) -> {opened:true}.
	// Windows: навигация в этом окне -> {navigate:url} (webview добавит «⟵ Чат»).
	mux.HandleFunc("/tool", func(w http.ResponseWriter, r *http.Request) {
		if cfg.Addr == "" {
			writeJSON(w, 200, map[string]interface{}{"ok": false, "error": "не подключено"})
			return
		}
		view := r.URL.Query().Get("view")
		url := strings.TrimRight(cfg.Addr, "/") + "/"
		if view != "" {
			url += "#n12view=" + view
		}
		if openTool(url) {
			writeJSON(w, 200, map[string]interface{}{"ok": true, "opened": true})
			return
		}
		writeJSON(w, 200, map[string]interface{}{"ok": true, "navigate": url})
	})

	mux.HandleFunc("/result", func(w http.ResponseWriter, r *http.Request) {
		if cfg.Addr == "" {
			writeJSON(w, 200, map[string]interface{}{"ok": false, "error": "не подключено"})
			return
		}
		b, _ := io.ReadAll(io.LimitReader(r.Body, 1<<20))
		code, out, err := forward("POST", cfg.Addr, "/api/v1/result", cfg.Key, b)
		if err != nil {
			writeJSON(w, 200, map[string]interface{}{"ok": false, "error": errText(err)})
			return
		}
		passThrough(w, code, out)
	})

	return mux
}

func passThrough(w http.ResponseWriter, code int, body []byte) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	if code == 0 {
		code = 200
	}
	w.WriteHeader(code)
	w.Write(body)
}

func errText(err error) string {
	s := err.Error()
	if strings.Contains(s, "connection refused") {
		return "соединение отклонено — облако выключено или порт закрыт"
	}
	if strings.Contains(s, "timeout") || strings.Contains(s, "deadline") {
		return "нет ответа (таймаут) — проверь адрес и сеть"
	}
	if strings.Contains(s, "no such host") || strings.Contains(s, "lookup") {
		return "адрес не найден"
	}
	return s
}

func freePort(pref int) int {
	for _, p := range []int{pref, 0} {
		ln, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", p))
		if err == nil {
			port := ln.Addr().(*net.TCPAddr).Port
			ln.Close()
			return port
		}
	}
	return pref
}

func main() {
	loadCfg()
	port := freePort(8068)
	ln, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", port))
	if err != nil {
		fmt.Fprintln(os.Stderr, "не удалось открыть локальный порт:", err)
		os.Exit(1)
	}
	srv := &http.Server{Handler: handler()}
	go srv.Serve(ln)
	home := fmt.Sprintf("http://127.0.0.1:%d/", port)
	runUI(home) // окно (Windows) или браузер (Linux) — см. os_*.go
}
