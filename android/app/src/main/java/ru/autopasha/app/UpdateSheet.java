package ru.autopasha.app;

/**
 * Плашка «вышла новая версия» поверх страницы кабинета.
 *
 * Рисуется в самой странице (теневой DOM, цвета и шрифт — токены кабинета
 * `--color-*`, `--font-*` из globals.css, так что светлая и тёмная темы
 * подхватываются сами), а не системным AlertDialog. Кнопки шлют команды
 * в приложение через `AutoPashaUpdate.postMessage` (Updater.command).
 *
 * Перед показом страница получает событие `autopasha:app-update` с тем же
 * состоянием: если кабинет когда-нибудь нарисует предложение сам, он делает
 * `preventDefault()`, и плашка приложения не появляется.
 */
final class UpdateSheet {
    private UpdateSheet() {
    }

    static String script(String json) {
        return "(function(s){try{" + JS + "}catch(e){}})(" + json + ")";
    }

    private static final String JS = String.join("\n",
        "var ev=new CustomEvent('autopasha:app-update',{detail:s,cancelable:true});",
        "var own=!window.dispatchEvent(ev);",
        "var host=document.getElementById('ap-app-update');",
        "var show=!own&&['available','downloading','permission','installing','ready','failed'].indexOf(s.state)>=0;",
        "if(!show){if(host)host.remove();return;}",
        "if(!host){host=document.createElement('div');host.id='ap-app-update';",
        " host.style.cssText='position:fixed;left:0;right:0;bottom:0;z-index:2147483000;pointer-events:none';",
        " host.attachShadow({mode:'open'});document.documentElement.appendChild(host);}",
        "var r=host.shadowRoot;",
        "var mb=function(n){return n>0?(n/1048576).toFixed(1).replace('.',',')+' МБ':''};",
        "var v=s.version?(' '+s.version):'';",
        "var store=s.channel==='rustore';",
        "var t='',p='',a=[],bar=false;",
        "if(s.state==='available'){t='Вышла версия'+v;p=(store?'Обновление придёт из RuStore':'Обновление')+(mb(s.size)?' весит '+mb(s.size):'')+'. Кабинет, дела и переписка останутся на месте.';a=[['start','Обновить',1],['later','Позже',0]];}",
        "else if(s.state==='downloading'){t='Загружаю обновление'+v;p=(s.progress||0)+'%'+(mb(s.size)?' из '+mb(s.size):'');bar=true;}",
        "else if(s.state==='permission'){t='Разрешите установку обновлений';p='Android спросит один раз: включите «Разрешить установку из этого источника» и вернитесь в приложение, обновление продолжится само.';a=[['permission','Открыть настройки',1],['later','Позже',0]];}",
        "else if(s.state==='installing'){t='Ставлю версию'+v;p='Подтвердите установку в окне Android. Если Google Play Защита предложит проверить приложение, согласитесь. АвтоПаша закроется на пару секунд и пришлёт уведомление, когда обновится.';}",
        "else if(s.state==='ready'){t='Обновление'+v+' загружено';p=store?'Осталось установить: RuStore перезапустит приложение.':'Осталось подтвердить установку в окне Android.';a=[['install','Установить',1],['later','Позже',0]];}",
        "else if(s.state==='failed'){t='Не получилось обновить';p=s.error||'Попробуйте ещё раз чуть позже.';a=[['start','Повторить',1],['later','Позже',0]];}",
        "var esc=function(x){return String(x).replace(/[&<>\"]/g,function(c){return {'&':'&amp;','<':'&lt;','>':'&gt;','\"':'&quot;'}[c]})};",
        "var css=':host{all:initial}'",
        "+'.w{pointer-events:auto;margin:0 auto;max-width:560px;padding:0 12px calc(12px + env(safe-area-inset-bottom))}'",
        "+'.c{background:var(--color-coal,#26211d);color:var(--color-white,#f7f4ef);border:1px solid color-mix(in oklch,var(--color-line,#3d3833) 70%,transparent);'",
        "+'border-radius:var(--radius-panel,20px);padding:18px 18px 16px;font-family:var(--font-sans,system-ui,sans-serif);'",
        "+'box-shadow:0 18px 60px -12px rgba(0,0,0,.55),0 0 80px -30px color-mix(in oklch,var(--color-hot,#e8572a) 45%,transparent);animation:u .32s cubic-bezier(.2,.8,.2,1)}'",
        "+'@keyframes u{from{transform:translateY(24px);opacity:0}to{transform:none;opacity:1}}'",
        "+'.k{display:flex;align-items:center;gap:8px;font-size:12px;letter-spacing:.06em;text-transform:uppercase;color:var(--color-hot-ink,var(--color-hot,#e8572a));margin:0 0 8px}'",
        "+'.d{width:8px;height:8px;border-radius:50%;background:var(--color-hot,#e8572a);box-shadow:0 0 0 4px color-mix(in oklch,var(--color-hot,#e8572a) 25%,transparent)}'",
        "+'.t{font-family:var(--font-display,var(--font-sans,system-ui));font-size:19px;font-weight:600;line-height:1.2;margin:0 0 6px}'",
        "+'.p{font-size:14.5px;line-height:1.45;color:var(--color-dim,#b3aca4);margin:0}'",
        "+'.g{height:6px;border-radius:6px;background:color-mix(in oklch,var(--color-line,#3d3833) 80%,transparent);overflow:hidden;margin:12px 0 2px}'",
        "+'.g i{display:block;height:100%;background:var(--color-hot,#e8572a);border-radius:6px;transition:width .3s}'",
        "+'.a{display:flex;gap:10px;margin-top:14px}'",
        "+'button{flex:1;font:600 15px/1 var(--font-sans,system-ui,sans-serif);padding:14px 16px;border-radius:var(--radius-tile,14px);border:1px solid transparent;cursor:pointer}'",
        "+'button.m{background:var(--color-hot,#e8572a);color:var(--color-on-hot,#2a1d14)}'",
        "+'button.s{flex:0 0 auto;background:transparent;color:var(--color-white,#f7f4ef);border-color:color-mix(in oklch,var(--color-line,#3d3833) 90%,transparent)}';",
        "var h='<style>'+css+'</style><div class=w><div class=c role=dialog aria-live=polite>'",
        "+'<p class=k><span class=d></span>АвтоПаша '+esc(s.current||'')+'</p>'",
        "+'<p class=t>'+esc(t)+'</p><p class=p>'+esc(p)+'</p>'",
        "+(bar?'<div class=g><i style=\"width:'+(s.progress||0)+'%\"></i></div>':'')",
        "+(a.length?'<div class=a>'+a.map(function(b){return '<button data-c=\"'+b[0]+'\" class=\"'+(b[2]?'m':'s')+'\">'+esc(b[1])+'</button>'}).join('')+'</div>':'')",
        "+'</div></div>';",
        "r.innerHTML=h;",
        "r.querySelectorAll('button').forEach(function(b){b.onclick=function(){try{AutoPashaUpdate.postMessage(b.getAttribute('data-c'))}catch(e){}}});"
    );
}
