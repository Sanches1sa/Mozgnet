//go:build windows

package main

import (
	webview2 "github.com/jchv/go-webview2"
	"os"
	"path/filepath"
)

func runUI(home string) {
	data := filepath.Join(os.Getenv("LOCALAPPDATA"), "neuro12-app", "webview")
	wv := webview2.NewWithOptions(webview2.WebViewOptions{
		AutoFocus: true,
		DataPath:  data,
		WindowOptions: webview2.WindowOptions{
			Title: "Star Gate", Width: 1180, Height: 820, Center: true,
		},
	})
	if wv == nil {
		// нет WebView2 Runtime — откроем в браузере по умолчанию
		exec_open(home)
		select {}
	}
	defer wv.Destroy()
	wv.Navigate(home)
	wv.Run()
}
