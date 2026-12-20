package dev.permalan.cloud

import java.util.Base64

/**
 * The page the browser shows when a cloud sign-in comes back to the mod's local callback
 * (http://127.0.0.1:port/...). Self-contained HTML: the logo is inlined, nothing is fetched
 * from the network. Spanish or English, following the game's language.
 */
object SignInPage {
    const val KOFI_URL = "https://ko-fi.com/lxgnzlz05"
    private const val CLOSE_SECONDS = 20

    private val logoDataUri: String? by lazy {
        runCatching {
            SignInPage::class.java.getResourceAsStream("/assets/permalan/icon.png")?.use {
                "data:image/png;base64," + Base64.getEncoder().encodeToString(it.readBytes())
            }
        }.getOrNull()
    }

    fun success(service: String, spanish: Boolean): String = page(
        spanish = spanish,
        ok = true,
        heading = if (spanish) "¡$service conectado!" else "$service connected!",
        body = if (spanish) "Ya puedes volver a Minecraft: PermaLAN sigue desde ahí."
        else "You can go back to Minecraft: PermaLAN takes it from here.",
    )

    fun failure(code: String, spanish: Boolean): String = page(
        spanish = spanish,
        ok = false,
        heading = if (spanish) "No se pudo terminar el inicio de sesión" else "Sign-in did not finish",
        body = (if (spanish) "Vuelve a Minecraft e inténtalo otra vez. Código: " else "Go back to Minecraft and try again. Code: ") +
            escapeHtml(code),
    )

    private fun page(spanish: Boolean, ok: Boolean, heading: String, body: String): String {
        val lang = if (spanish) "es" else "en"
        val accent = if (ok) "#5fd068" else "#ff6b6b"
        val logo = logoDataUri?.let { "<img class=\"logo\" src=\"$it\" alt=\"PermaLAN\">" } ?: ""
        val closing = if (spanish) "Esta pestaña se cerrará en <b id=\"s\">$CLOSE_SECONDS</b> s."
        else "This tab will close in <b id=\"s\">$CLOSE_SECONDS</b> s."
        val closeManually = if (spanish) "Ya puedes cerrar esta pestaña." else "You can close this tab now."
        val closeNow = if (spanish) "Cerrar ahora" else "Close now"
        val kofiText = if (spanish) "¿Te gusta PermaLAN? Es gratis y lo hago en mi tiempo libre. Si quieres apoyarlo, invítame a un café en Ko-fi ☕"
        else "Enjoying PermaLAN? It's free and made in my spare time. If you'd like to support it, buy me a coffee on Ko-fi ☕"
        val kofiButton = if (spanish) "Apoyar en Ko-fi" else "Support on Ko-fi"
        return """<!DOCTYPE html><html lang="$lang"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>PermaLAN</title>
<style>
*{box-sizing:border-box}body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;
background:#16181d radial-gradient(circle at 50% 0,#2a2f3a 0,#16181d 70%);color:#e8e8e8;
font-family:system-ui,-apple-system,"Segoe UI",Roboto,sans-serif}
.card{width:min(460px,92vw);background:#1f2229;border:1px solid #343944;border-radius:14px;padding:32px 28px;
text-align:center;box-shadow:0 12px 40px rgba(0,0,0,.45)}
.logo{width:88px;height:88px;border-radius:12px}
h1{margin:16px 0 8px;font-size:22px;color:$accent}p{margin:6px 0;line-height:1.5;color:#c9ccd3}
.muted{color:#8b909c;font-size:14px;margin-top:14px}
button{margin-top:10px;background:#343944;color:#e8e8e8;border:0;border-radius:8px;padding:8px 16px;font-size:14px;cursor:pointer}
button:hover{background:#414755}
.kofi{margin-top:24px;padding-top:18px;border-top:1px solid #343944;font-size:14px;color:#aab0bc}
.kofi a{display:inline-block;margin-top:10px;background:#ff5e5b;color:#fff;text-decoration:none;font-weight:600;
border-radius:8px;padding:9px 18px}.kofi a:hover{background:#ff4744}
</style></head><body><div class="card">$logo
<h1>$heading</h1><p>$body</p>
<p class="muted" id="c">$closing</p><button onclick="window.close()">$closeNow</button>
<div class="kofi">$kofiText<br><a href="$KOFI_URL" target="_blank" rel="noopener">$kofiButton</a></div>
</div><script>
var n=$CLOSE_SECONDS,s=document.getElementById('s'),c=document.getElementById('c');
var t=setInterval(function(){n--;if(s)s.textContent=n;if(n<=0){clearInterval(t);window.close();
setTimeout(function(){c.textContent=${jsString(closeManually)};},300);}},1000);
</script></body></html>"""
    }

    private fun jsString(text: String): String =
        "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    fun escapeHtml(text: String): String = buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }
}
