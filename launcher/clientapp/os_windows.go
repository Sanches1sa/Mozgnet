//go:build windows

package main

import (
	"os"
	"path/filepath"
	"strings"

	webview2 "github.com/jchv/go-webview2"
)

// JS, впрыскиваемый в КАЖДУЮ страницу окна. На страницах облака (не на локальной
// странице клиента) добавляет кнопку «⟵ Чат» и, если задан #n12view=applab|desktop,
// открывает нужный экран панели.
const injectJS = `
(function(){
  if(window.__N12CLIENT__) return;
  if(location.hostname==='127.0.0.1'||location.hostname==='localhost') return;
  function addBack(){ if(document.getElementById('n12back'))return;
    var b=document.createElement('button');b.id='n12back';b.textContent='\u27f5 \u0427\u0430\u0442';
    b.style.cssText='position:fixed;left:14px;bottom:14px;z-index:2147483647;background:#54dbc1;color:#06261f;border:none;border-radius:10px;padding:9px 15px;font:600 13px sans-serif;cursor:pointer;box-shadow:0 6px 20px rgba(0,0,0,.45)';
    b.onclick=function(){window.location.href='__HOME__';};document.body.appendChild(b);}
  if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',addBack);else addBack();
  var m=/n12view=([a-z]+)/.exec(location.hash||'');
  if(m){var n=0,iv=setInterval(function(){n++;try{if(window.showView){window.showView(m[1]);clearInterval(iv);}}catch(e){}if(n>50)clearInterval(iv);},300);}
})();
`

// openTool на Windows возвращает false: экран облака открывается в этом же окне
// (webview впрыскивает кнопку «⟵ Чат» и вызывает showView). Отдельное окно не нужно.
func openTool(url string) bool { return false }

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
		exec_open(home)
		select {}
	}
	defer wv.Destroy()
	wv.Init(strings.ReplaceAll(injectJS, "__HOME__", home))
	wv.Navigate(home)
	wv.Run()
}
